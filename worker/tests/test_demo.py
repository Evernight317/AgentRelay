from __future__ import annotations

import json
from dataclasses import replace
from typing import NoReturn

import pytest

from agentrelay_worker.errors import ApprovalRequested, ExecutionError, RetryableExecutionError
from agentrelay_worker.executors.demo import DemoExecutor
from agentrelay_worker.serialization import canonical_json


class RecordingContext:
    def __init__(self) -> None:
        self.checkpoints: list[str] = []
        self.awaiting: list[bool] = []

    def checkpoint(self, checkpoint: str, awaiting_approval: bool = False) -> None:
        self.checkpoints.append(checkpoint)
        self.awaiting.append(awaiting_approval)

    def request_approval(self, checkpoint: str) -> NoReturn:
        self.checkpoint(checkpoint, True)
        raise ApprovalRequested("wait")

    def check_active(self) -> None:
        return None

    def sleep(self, seconds: float) -> None:
        return None


def test_demo_has_three_checkpointed_steps_and_json_result(make_claim) -> None:
    context = RecordingContext()
    result_raw = DemoExecutor(step_delay=0).execute(make_claim(), context)
    result = json.loads(result_raw)

    assert [json.loads(item)["nextStep"] for item in context.checkpoints] == [1, 2, 3]
    assert result["answer"] == "demo: hello"
    assert result["completedSteps"] == ["prepare", "process", "respond"]
    assert result["resumedFromStep"] == 0
    assert result["steps"]["process"] == {"length": 5, "normalized": "hello"}


def test_demo_resumes_from_checkpoint_without_repeating_steps(make_claim) -> None:
    checkpoint = canonical_json(
        {
            "version": 1,
            "nextStep": 2,
            "steps": {
                "prepare": {"input": "hello"},
                "process": {"length": 5, "normalized": "hello"},
            },
            "failedOnce": False,
            "approvalRequested": False,
        }
    )
    context = RecordingContext()
    result = json.loads(
        DemoExecutor(step_delay=0).execute(make_claim(checkpoint=checkpoint, attempt=2), context)
    )
    assert result["resumedFromStep"] == 2
    assert [json.loads(item)["nextStep"] for item in context.checkpoints] == [3]


def test_fail_once_marker_in_checkpoint_makes_retry_succeed(make_claim) -> None:
    executor = DemoExecutor(step_delay=0)
    claim = make_claim(payload='{"input":"hello","fail_once":true}')
    first = RecordingContext()
    with pytest.raises(RetryableExecutionError):
        executor.execute(claim, first)

    saved = json.loads(first.checkpoints[-1])
    assert saved["nextStep"] == 2
    assert saved["failedOnce"] is True

    second = RecordingContext()
    retry = replace(
        claim, checkpoint=first.checkpoints[-1], attempt=claim.attempt + 1, fencing_token=2
    )
    result = json.loads(executor.execute(retry, second))
    assert result["answer"] == "demo: hello"
    assert result["resumedFromStep"] == 2
    assert [json.loads(item)["nextStep"] for item in second.checkpoints] == [3]


def test_await_approval_releases_then_resumes_after_step_one(make_claim) -> None:
    executor = DemoExecutor(step_delay=0)
    claim = make_claim(payload='{"input":"hello","await_approval":true}')
    first = RecordingContext()
    with pytest.raises(ApprovalRequested):
        executor.execute(claim, first)

    assert first.awaiting[-1] is True
    saved = json.loads(first.checkpoints[-1])
    assert saved["nextStep"] == 1
    assert saved["approvalRequested"] is True

    second = RecordingContext()
    retry = replace(claim, checkpoint=first.checkpoints[-1], attempt=2, fencing_token=2)
    result = json.loads(executor.execute(retry, second))
    assert result["resumedFromStep"] == 1
    assert result["answer"] == "demo: hello"
    assert True not in second.awaiting


def test_demo_supports_extended_fault_injection_steps_and_message(make_claim) -> None:
    context = RecordingContext()
    claim = make_claim(payload='{"message":"long-running","steps":5}')
    result = json.loads(DemoExecutor(step_delay=0).execute(claim, context))

    assert result["answer"] == "demo: long-running"
    assert result["completedSteps"] == ["prepare", "process", "respond", "step_4", "step_5"]
    assert [json.loads(item)["nextStep"] for item in context.checkpoints] == [1, 2, 3, 4, 5]


@pytest.mark.parametrize("steps", [True, 2, 1001, "30"])
def test_demo_rejects_invalid_step_count(make_claim, steps) -> None:
    claim = make_claim(payload=canonical_json({"steps": steps}))
    with pytest.raises(ExecutionError, match="steps"):
        DemoExecutor(step_delay=0).execute(claim, RecordingContext())
