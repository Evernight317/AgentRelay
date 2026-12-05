"""Registered demo tools with deterministic hashing and confined file I/O.

The directory checks are a convenience boundary, not a sandbox for malicious code.
"""

from __future__ import annotations

import ast
import hashlib
import json
import math
import os
import tempfile
from pathlib import Path
from typing import TYPE_CHECKING, Any, Callable, Mapping

from .client import ControlPlaneClient
from .errors import ToolError, ToolValidationError
from .models import Claim
from .serialization import canonical_json

if TYPE_CHECKING:
    from .executors.base import ExecutionContext


class ToolClient:
    """Prepare/execute/complete demo tools through the internal tool-call API."""

    def __init__(
        self,
        control_plane: ControlPlaneClient,
        worker_id: str,
        workspace: str | Path,
    ) -> None:
        self.control_plane = control_plane
        self.worker_id = worker_id
        self.workspace = Path(workspace).resolve()
        self.workspace.mkdir(parents=True, exist_ok=True)
        self._handlers: dict[str, Callable[[Mapping[str, Any]], dict[str, Any]]] = {
            "calculate": self._calculate,
            "file.read": self._file_read,
            "file.write": self._file_write,
        }

    @staticmethod
    def request_hash(tool_name: str, arguments: Mapping[str, Any]) -> str:
        request = canonical_json({"arguments": arguments, "toolName": tool_name})
        return hashlib.sha256(request.encode("utf-8")).hexdigest()

    def call(
        self,
        claim: Claim,
        tool_name: str,
        arguments: Mapping[str, Any],
        *,
        call_key: str,
        context: ExecutionContext | None = None,
    ) -> Any:
        if tool_name not in self._handlers:
            raise ToolValidationError(f"unsupported demo tool: {tool_name}")
        if not call_key:
            raise ToolValidationError("call_key must not be empty")
        normalized = self._normalize_arguments(tool_name, arguments)
        request_hash = self.request_hash(tool_name, normalized)
        _check(context)
        preparation = self.control_plane.prepare_tool_call(
            node_id=claim.node_id,
            worker_id=self.worker_id,
            fencing_token=claim.fencing_token,
            call_key=call_key,
            tool_name=tool_name,
            request_hash=request_hash,
            idempotent=True,
        )
        _check(context)
        if not preparation.should_execute:
            if preparation.result is None:
                raise ToolError(
                    f"tool call {preparation.call_id} is not executable and has no result"
                )
            try:
                return json.loads(preparation.result)
            except json.JSONDecodeError as exc:
                raise ToolError("stored tool result is not valid JSON") from exc

        result = self._handlers[tool_name](normalized)
        encoded_result = canonical_json(result)
        _check(context)
        self.control_plane.complete_tool_call(
            preparation.call_id,
            node_id=claim.node_id,
            worker_id=self.worker_id,
            fencing_token=claim.fencing_token,
            result=encoded_result,
        )
        return result

    def calculate(
        self,
        claim: Claim,
        expression: str,
        *,
        call_key: str | None = None,
        context: ExecutionContext | None = None,
    ) -> Any:
        key = call_key or "calculate-" + _stable_key(expression)
        return self.call(
            claim, "calculate", {"expression": expression}, call_key=key, context=context
        )

    def file_read(
        self,
        claim: Claim,
        path: str,
        *,
        call_key: str | None = None,
        context: ExecutionContext | None = None,
    ) -> Any:
        normalized = self._resolve(path)[1]
        key = call_key or "file.read-" + _stable_key(normalized)
        return self.call(
            claim, "file.read", {"path": normalized}, call_key=key, context=context
        )

    def file_write(
        self,
        claim: Claim,
        path: str,
        content: str,
        *,
        call_key: str | None = None,
        context: ExecutionContext | None = None,
    ) -> Any:
        normalized = self._resolve(path)[1]
        # The default logical call is stable for this node and target path. Supply
        # distinct explicit keys when a node intentionally writes a path more than once.
        key = call_key or "file.write-" + _stable_key(normalized)
        return self.call(
            claim,
            "file.write",
            {"path": normalized, "content": content},
            call_key=key,
            context=context,
        )

    def _normalize_arguments(
        self, tool_name: str, arguments: Mapping[str, Any]
    ) -> dict[str, Any]:
        if tool_name == "calculate":
            expression = arguments.get("expression")
            if not isinstance(expression, str):
                raise ToolValidationError("calculate.expression must be a string")
            return {"expression": expression}
        path = arguments.get("path")
        if not isinstance(path, str):
            raise ToolValidationError(f"{tool_name}.path must be a string")
        normalized_path = self._resolve(path)[1]
        if tool_name == "file.read":
            return {"path": normalized_path}
        content = arguments.get("content")
        if not isinstance(content, str):
            raise ToolValidationError("file.write.content must be a string")
        return {"path": normalized_path, "content": content}

    def _resolve(self, user_path: str) -> tuple[Path, str]:
        if not user_path:
            raise ToolValidationError("path must not be empty")
        supplied = Path(user_path)
        if supplied.is_absolute() or supplied.drive:
            raise ToolValidationError("absolute paths are not allowed")
        try:
            target = (self.workspace / supplied).resolve()
            relative = target.relative_to(self.workspace)
        except (OSError, ValueError) as exc:
            raise ToolValidationError("path escapes the configured work directory") from exc
        normalized = relative.as_posix()
        if normalized in {"", "."}:
            raise ToolValidationError("path must name a file inside the work directory")
        return target, normalized

    def _file_read(self, arguments: Mapping[str, Any]) -> dict[str, Any]:
        target, normalized = self._resolve(arguments["path"])
        try:
            data = target.read_bytes()
            content = data.decode("utf-8")
        except (OSError, UnicodeError) as exc:
            raise ToolError(f"file.read failed for {normalized}: {exc}") from exc
        return {
            "content": content,
            "path": normalized,
            "sha256": hashlib.sha256(data).hexdigest(),
            "size": len(data),
        }

    def _file_write(self, arguments: Mapping[str, Any]) -> dict[str, Any]:
        target, normalized = self._resolve(arguments["path"])
        data = arguments["content"].encode("utf-8")
        temporary: str | None = None
        try:
            target.parent.mkdir(parents=True, exist_ok=True)
            # Resolve again after creating parents so existing symlinked directories
            # cannot silently redirect the atomic replacement outside the root.
            target, normalized = self._resolve(normalized)
            descriptor, temporary = tempfile.mkstemp(
                dir=target.parent, prefix=f".{target.name}.", suffix=".tmp"
            )
            with os.fdopen(descriptor, "wb") as stream:
                stream.write(data)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temporary, target)
            temporary = None
        except OSError as exc:
            raise ToolError(f"file.write failed for {normalized}: {exc}") from exc
        finally:
            if temporary is not None:
                try:
                    os.unlink(temporary)
                except FileNotFoundError:
                    pass
        return {
            "bytes": len(data),
            "path": normalized,
            "sha256": hashlib.sha256(data).hexdigest(),
        }

    @staticmethod
    def _calculate(arguments: Mapping[str, Any]) -> dict[str, Any]:
        expression = arguments["expression"]
        if len(expression) > 512:
            raise ToolValidationError("expression is too long")
        try:
            tree = ast.parse(expression, mode="eval")
        except SyntaxError as exc:
            raise ToolValidationError("invalid mathematical expression") from exc
        if sum(1 for _ in ast.walk(tree)) > 64:
            raise ToolValidationError("expression has too many operations")
        value = _evaluate(tree.body)
        if isinstance(value, float) and not math.isfinite(value):
            raise ToolValidationError("expression result must be finite")
        return {"expression": expression, "result": value}


def _check(context: ExecutionContext | None) -> None:
    if context is not None:
        context.check_active()


def _stable_key(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()[:32]


def _evaluate(node: ast.AST) -> int | float:
    if isinstance(node, ast.Constant):
        if isinstance(node.value, bool) or not isinstance(node.value, (int, float)):
            raise ToolValidationError("only numeric literals are allowed")
        return node.value
    if isinstance(node, ast.UnaryOp) and isinstance(node.op, (ast.UAdd, ast.USub)):
        value = _evaluate(node.operand)
        return value if isinstance(node.op, ast.UAdd) else -value
    if isinstance(node, ast.BinOp) and isinstance(
        node.op, (ast.Add, ast.Sub, ast.Mult, ast.Div, ast.FloorDiv, ast.Mod, ast.Pow)
    ):
        left = _evaluate(node.left)
        right = _evaluate(node.right)
        if isinstance(node.op, ast.Pow) and abs(right) > 1024:
            raise ToolValidationError("exponent magnitude is limited to 1024")
        try:
            if isinstance(node.op, ast.Add):
                return left + right
            if isinstance(node.op, ast.Sub):
                return left - right
            if isinstance(node.op, ast.Mult):
                return left * right
            if isinstance(node.op, ast.Div):
                return left / right
            if isinstance(node.op, ast.FloorDiv):
                return left // right
            if isinstance(node.op, ast.Mod):
                return left % right
            return left**right
        except (ArithmeticError, OverflowError) as exc:
            raise ToolValidationError(f"invalid arithmetic operation: {exc}") from exc
    raise ToolValidationError(
        f"disallowed expression element: {type(node).__name__}; only arithmetic is supported"
    )
