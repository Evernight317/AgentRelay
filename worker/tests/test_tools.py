from __future__ import annotations

import hashlib
import os
from pathlib import Path
from unittest.mock import patch

import httpx
import pytest
import respx

from agentrelay_worker.errors import ToolValidationError
from agentrelay_worker.models import ToolPreparation
from agentrelay_worker.serialization import canonical_json
from agentrelay_worker.tools import ToolClient


class LocalControlPlane:
    def __init__(self) -> None:
        self.prepared: list[dict] = []
        self.completed: list[tuple[str, dict]] = []

    def prepare_tool_call(self, **kwargs) -> ToolPreparation:
        self.prepared.append(kwargs)
        return ToolPreparation("local-call", True, "PREPARED", None)

    def complete_tool_call(self, call_id: str, **kwargs) -> None:
        self.completed.append((call_id, kwargs))


def test_calculate_supports_arithmetic_without_eval(tmp_path: Path, make_claim) -> None:
    control_plane = LocalControlPlane()
    tools = ToolClient(control_plane, "worker-01", tmp_path)  # type: ignore[arg-type]
    result = tools.calculate(make_claim(), "2 + 3 * 4 - 5 / 2")
    assert result == {"expression": "2 + 3 * 4 - 5 / 2", "result": 11.5}
    assert control_plane.completed[0][1]["result"] == canonical_json(result)


@pytest.mark.parametrize(
    "expression",
    [
        "__import__('os').system('echo unsafe')",
        "open('secret.txt').read()",
        "(1).__class__.__mro__",
        "lambda: 1",
        "[1, 2, 3]",
        "True + 1",
        "2 ** 1025",
    ],
)
def test_calculate_rejects_dangerous_or_non_arithmetic_expressions(
    tmp_path: Path, make_claim, expression: str
) -> None:
    control_plane = LocalControlPlane()
    tools = ToolClient(control_plane, "worker-01", tmp_path)  # type: ignore[arg-type]
    with pytest.raises(ToolValidationError):
        tools.calculate(make_claim(), expression)
    assert control_plane.completed == []


@pytest.mark.parametrize("tool_name", ["file.read", "file.write"])
def test_path_traversal_is_rejected_before_prepare(
    tmp_path: Path, make_claim, tool_name: str
) -> None:
    control_plane = LocalControlPlane()
    tools = ToolClient(control_plane, "worker-01", tmp_path / "root")  # type: ignore[arg-type]
    with pytest.raises(ToolValidationError, match="escapes"):
        if tool_name == "file.read":
            tools.file_read(make_claim(), "../escape.txt")
        else:
            tools.file_write(make_claim(), "../escape.txt", "must not be written")
    assert control_plane.prepared == []
    assert not (tmp_path / "escape.txt").exists()


def test_file_read_is_confined_and_returns_content(tmp_path: Path, make_claim) -> None:
    (tmp_path / "input.txt").write_text("hello", encoding="utf-8")
    tools = ToolClient(LocalControlPlane(), "worker-01", tmp_path)  # type: ignore[arg-type]
    result = tools.file_read(make_claim(), "input.txt")
    assert result["content"] == "hello"
    assert result["path"] == "input.txt"
    assert result["size"] == 5


@respx.mock
def test_file_write_hash_stable_call_key_atomic_replace_and_idempotent_replay(
    tmp_path: Path, make_claim
) -> None:
    content = "hello"
    expected_result = canonical_json(
        {
            "bytes": 5,
            "path": "out/report.txt",
            "sha256": hashlib.sha256(content.encode()).hexdigest(),
        }
    )
    prepare = respx.post("http://cp/internal/v1/tool-calls:prepare").mock(
        side_effect=[
            httpx.Response(
                200,
                json={
                    "callId": "call-1",
                    "shouldExecute": True,
                    "status": "PREPARED",
                    "result": None,
                },
            ),
            httpx.Response(
                200,
                json={
                    "callId": "call-1",
                    "shouldExecute": False,
                    "status": "SUCCEEDED",
                    "result": expected_result,
                },
            ),
        ]
    )
    complete = respx.post("http://cp/internal/v1/tool-calls/call-1/complete").respond(204)
    from agentrelay_worker.client import ControlPlaneClient

    with ControlPlaneClient("http://cp", "secret") as control_plane:
        tools = ToolClient(control_plane, "worker-01", tmp_path)
        with patch("agentrelay_worker.tools.os.replace", wraps=os.replace) as atomic_replace:
            first = tools.file_write(
                make_claim(), "out/report.txt", content, call_key="write-report"
            )
            second = tools.file_write(
                make_claim(), "out/report.txt", content, call_key="write-report"
            )

    assert first == second
    assert (tmp_path / "out" / "report.txt").read_text(encoding="utf-8") == content
    assert list((tmp_path / "out").glob("*.tmp")) == []
    assert atomic_replace.call_count == 1
    assert complete.call_count == 1
    assert prepare.call_count == 2

    expected_request = canonical_json(
        {
            "arguments": {"content": content, "path": "out/report.txt"},
            "toolName": "file.write",
        }
    )
    expected_hash = hashlib.sha256(expected_request.encode("utf-8")).hexdigest()
    bodies = [call.request.content for call in prepare.calls]
    assert bodies[0] == bodies[1]
    for body in bodies:
        import json

        data = json.loads(body)
        assert data["callKey"] == "write-report"
        assert data["requestHash"] == expected_hash
        assert len(data["requestHash"]) == 64
        assert data["idempotent"] is True


def test_file_write_request_hash_changes_with_arguments(tmp_path: Path) -> None:
    first = ToolClient.request_hash("file.write", {"path": "a.txt", "content": "one"})
    second = ToolClient.request_hash("file.write", {"path": "a.txt", "content": "two"})
    assert first != second
