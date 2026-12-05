"""Deterministic three-step executor used for recovery demonstrations."""

from __future__ import annotations

import json
from typing import Any

from ..errors import ExecutionError, RetryableExecutionError
from ..models import Claim
from ..serialization import canonical_json
from .base import ExecutionContext, Executor


class DemoExecutor(Executor):
    node_type = "demo"
    _step_names = ("prepare", "process", "respond")

    def __init__(self, step_delay: float = 0.2) -> None:
        if step_delay < 0:
            raise ValueError("step_delay must be >= 0")
        self.step_delay = step_delay

    def execute(self, claim: Claim, context: ExecutionContext) -> str:
        payload = self._object(claim.payload, "payload")
        total_steps = payload.get("steps", len(self._step_names))
        if (
            not isinstance(total_steps, int)
            or isinstance(total_steps, bool)
            or not len(self._step_names) <= total_steps <= 1000
        ):
            raise ExecutionError("demo payload steps must be an integer between 3 and 1000")
        state = self._checkpoint(claim.checkpoint, total_steps)
        start_step = state["nextStep"]
        text = payload.get("input", payload.get("text", payload.get("message", "")))
        if not isinstance(text, str):
            raise ExecutionError("demo payload input/text/message must be a string")
        await_approval = payload.get("await_approval", False)
        fail_once = payload.get("fail_once", False)
        if not isinstance(await_approval, bool) or not isinstance(fail_once, bool):
            raise ExecutionError("demo await_approval and fail_once must be booleans")

        for index in range(start_step, total_steps):
            context.check_active()
            if self.step_delay:
                context.sleep(self.step_delay)
            context.check_active()
            name = (
                self._step_names[index]
                if index < len(self._step_names)
                else f"step_{index + 1}"
            )
            if index == 0:
                value: dict[str, Any] = {"input": text}
            elif index == 1:
                value = {"length": len(text), "normalized": text.strip()}
            elif index == 2:
                value = {"answer": f"demo: {text.strip()}"}
            else:
                value = {"iteration": index + 1}
                name = f"step_{index + 1}"

            state["steps"][name] = value
            state["nextStep"] = index + 1
            context.checkpoint(canonical_json(state))

            if index == 0 and await_approval and not state["approvalRequested"]:
                state["approvalRequested"] = True
                context.request_approval(canonical_json(state))

            if index == 1 and fail_once and not state["failedOnce"]:
                # Persist the marker before failing: the retry must resume at step 3,
                # rather than relying on wall-clock state or an in-process counter.
                state["failedOnce"] = True
                context.checkpoint(canonical_json(state))
                raise RetryableExecutionError("demo fail_once requested")

        context.check_active()
        return canonical_json(
            {
                "answer": state["steps"]["respond"]["answer"],
                "completedSteps": list(state["steps"]),
                "nodeKey": claim.node_key,
                "resumedFromStep": start_step,
                "steps": state["steps"],
            }
        )

    @staticmethod
    def _object(raw: str, label: str) -> dict[str, Any]:
        try:
            value = json.loads(raw or "{}")
        except (TypeError, json.JSONDecodeError) as exc:
            raise ExecutionError(f"demo {label} must be valid JSON") from exc
        if not isinstance(value, dict):
            raise ExecutionError(f"demo {label} must be a JSON object")
        return value

    def _checkpoint(self, raw: str | None, total_steps: int) -> dict[str, Any]:
        if raw is None:
            return {
                "version": 1,
                "nextStep": 0,
                "steps": {},
                "failedOnce": False,
                "approvalRequested": False,
            }
        state = self._object(raw, "checkpoint")
        next_step = state.get("nextStep")
        if (
            state.get("version") != 1
            or not isinstance(next_step, int)
            or isinstance(next_step, bool)
            or not 0 <= next_step <= total_steps
            or not isinstance(state.get("steps"), dict)
            or not isinstance(state.get("failedOnce"), bool)
            or not isinstance(state.get("approvalRequested"), bool)
        ):
            raise ExecutionError("demo checkpoint has an unsupported schema")
        return state
