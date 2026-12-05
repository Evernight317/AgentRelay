"""Typed forms of the documented internal API payloads."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Mapping

from .errors import ControlPlaneResponseError


def _required(data: Mapping[str, Any], name: str, expected: type) -> Any:
    value = data.get(name)
    if not isinstance(value, expected) or isinstance(value, bool) and expected is int:
        raise ControlPlaneResponseError(
            f"response field {name!r} must be {expected.__name__}"
        )
    return value


@dataclass(frozen=True, slots=True)
class Claim:
    node_id: str
    task_id: str
    node_key: str
    node_type: str
    payload: str
    dependencies: list[Any]
    checkpoint: str | None
    fencing_token: int
    attempt: int
    max_attempts: int
    lease_expires_at: str

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> "Claim":
        checkpoint = data.get("checkpoint")
        if checkpoint is not None and not isinstance(checkpoint, str):
            raise ControlPlaneResponseError("response field 'checkpoint' must be a string or null")
        return cls(
            node_id=_required(data, "nodeId", str),
            task_id=_required(data, "taskId", str),
            node_key=_required(data, "nodeKey", str),
            node_type=_required(data, "nodeType", str),
            payload=_required(data, "payload", str),
            dependencies=list(_required(data, "dependencies", list)),
            checkpoint=checkpoint,
            fencing_token=_required(data, "fencingToken", int),
            attempt=_required(data, "attempt", int),
            max_attempts=_required(data, "maxAttempts", int),
            lease_expires_at=_required(data, "leaseExpiresAt", str),
        )


@dataclass(frozen=True, slots=True)
class ToolPreparation:
    call_id: str
    should_execute: bool
    status: str
    result: str | None

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> "ToolPreparation":
        result = data.get("result")
        if result is not None and not isinstance(result, str):
            raise ControlPlaneResponseError("response field 'result' must be a string or null")
        return cls(
            call_id=_required(data, "callId", str),
            should_execute=_required(data, "shouldExecute", bool),
            status=_required(data, "status", str),
            result=result,
        )
