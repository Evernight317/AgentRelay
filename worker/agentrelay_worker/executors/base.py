"""Service-provider interface for node executors."""

from __future__ import annotations

from abc import ABC, abstractmethod
from typing import NoReturn, Protocol

from ..errors import ExecutionError
from ..models import Claim


class ExecutionContext(Protocol):
    """Lease-aware operations made available to an executor."""

    def checkpoint(self, checkpoint: str, awaiting_approval: bool = False) -> None:
        """Persist an executor-defined checkpoint string."""

    def request_approval(self, checkpoint: str) -> NoReturn:
        """Save a checkpoint, release the lease, and unwind execution."""

    def check_active(self) -> None:
        """Raise if shutdown or a lease conflict has stopped this execution."""

    def sleep(self, seconds: float) -> None:
        """Sleep cooperatively, waking immediately on cancellation."""


class Executor(ABC):
    """Implementations return the JSON string passed to the complete API."""

    node_type: str

    @abstractmethod
    def execute(self, claim: Claim, context: ExecutionContext) -> str:
        """Execute one claimed node."""


class ExecutorRegistry:
    def __init__(self) -> None:
        self._executors: dict[str, Executor] = {}

    def register(self, executor: Executor) -> None:
        if not executor.node_type:
            raise ValueError("executor.node_type must not be empty")
        if executor.node_type in self._executors:
            raise ValueError(f"duplicate executor for {executor.node_type!r}")
        self._executors[executor.node_type] = executor

    def get(self, node_type: str) -> Executor:
        try:
            return self._executors[node_type]
        except KeyError as exc:
            raise ExecutionError(f"no executor registered for {node_type!r}") from exc

    @property
    def supported_types(self) -> tuple[str, ...]:
        return tuple(self._executors)

    def close(self) -> None:
        for executor in self._executors.values():
            close = getattr(executor, "close", None)
            if close is not None:
                close()
