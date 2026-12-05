"""Domain exceptions used by the worker."""

from __future__ import annotations


class WorkerError(Exception):
    """Base class for expected worker errors."""


class ConfigurationError(WorkerError):
    """The environment does not describe a usable worker."""


class ControlPlaneError(WorkerError):
    """Base class for control-plane HTTP failures."""


class ControlPlaneTransportError(ControlPlaneError):
    """The request did not produce an HTTP response."""


class ControlPlaneResponseError(ControlPlaneError):
    """A successful response did not match the documented schema."""


class ControlPlaneAPIError(ControlPlaneError):
    """The control plane returned an unsuccessful HTTP status."""

    def __init__(
        self,
        message: str,
        *,
        status_code: int,
        method: str,
        path: str,
        response_body: str = "",
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.method = method
        self.path = path
        self.response_body = response_body


class AuthenticationError(ControlPlaneAPIError):
    """The worker token was rejected."""


class LeaseConflictError(ControlPlaneAPIError):
    """The worker no longer owns the node lease or call arguments conflict."""

    def __init__(
        self,
        message: str = "lease or fencing-token conflict",
        *,
        status_code: int = 409,
        method: str = "",
        path: str = "",
        response_body: str = "",
    ) -> None:
        super().__init__(
            message,
            status_code=status_code,
            method=method,
            path=path,
            response_body=response_body,
        )


class ExecutionError(WorkerError):
    """An executor failed and the failure may be reported to the control plane."""

    def __init__(self, message: str, *, retryable: bool = False) -> None:
        super().__init__(message)
        self.retryable = retryable


class RetryableExecutionError(ExecutionError):
    """A deliberate transient failure; a later attempt may resume."""

    def __init__(self, message: str) -> None:
        super().__init__(message, retryable=True)


class ExecutionCancelled(WorkerError):
    """Execution stopped because the worker is shutting down."""


class ApprovalRequested(WorkerError):
    """A checkpoint was saved and the node is waiting for human approval."""


class ToolError(WorkerError):
    """A tool request could not be completed."""


class ToolValidationError(ToolError):
    """Tool arguments violate the tool's input or path restrictions."""
