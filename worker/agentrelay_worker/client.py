"""Synchronous httpx implementation of the Worker internal API."""

from __future__ import annotations

from types import TracebackType
from typing import Any, Sequence

import httpx

from .errors import (
    AuthenticationError,
    ControlPlaneAPIError,
    ControlPlaneResponseError,
    ControlPlaneTransportError,
    LeaseConflictError,
)
from .models import Claim, ToolPreparation


class ControlPlaneClient:
    """Small API client; every request carries ``X-Worker-Token``."""

    def __init__(
        self,
        base_url: str,
        worker_token: str,
        *,
        timeout: float = 15.0,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        self._client = httpx.Client(
            base_url=base_url.rstrip("/"),
            headers={"X-Worker-Token": worker_token},
            timeout=timeout,
            follow_redirects=False,
            transport=transport,
        )

    def close(self) -> None:
        self._client.close()

    def __enter__(self) -> "ControlPlaneClient":
        return self

    def __exit__(
        self,
        exc_type: type[BaseException] | None,
        exc: BaseException | None,
        traceback: TracebackType | None,
    ) -> None:
        self.close()

    def claim(
        self, worker_id: str, supported_types: Sequence[str], lease_seconds: int
    ) -> Claim | None:
        response = self._request(
            "POST",
            "/internal/v1/claims",
            json={
                "workerId": worker_id,
                "supportedTypes": list(supported_types),
                "leaseSeconds": lease_seconds,
            },
        )
        if response is None:
            return None
        return Claim.from_dict(self._json_object(response, "POST", "/internal/v1/claims"))

    def heartbeat(self, node_id: str, worker_id: str, fencing_token: int, lease_seconds: int) -> None:
        self._request(
            "POST",
            f"/internal/v1/leases/{node_id}/heartbeat",
            json={
                "workerId": worker_id,
                "fencingToken": fencing_token,
                "leaseSeconds": lease_seconds,
            },
        )

    def checkpoint(
        self,
        node_id: str,
        worker_id: str,
        fencing_token: int,
        checkpoint: str,
        awaiting_approval: bool = False,
    ) -> None:
        self._request(
            "PUT",
            f"/internal/v1/nodes/{node_id}/checkpoint",
            json={
                "workerId": worker_id,
                "fencingToken": fencing_token,
                "checkpoint": checkpoint,
                "awaitingApproval": awaiting_approval,
            },
        )

    def complete(self, node_id: str, worker_id: str, fencing_token: int, result: str) -> None:
        self._request(
            "POST",
            f"/internal/v1/nodes/{node_id}/complete",
            json={
                "workerId": worker_id,
                "fencingToken": fencing_token,
                "result": result,
            },
        )

    def fail(
        self,
        node_id: str,
        worker_id: str,
        fencing_token: int,
        error: str,
        retryable: bool,
    ) -> None:
        self._request(
            "POST",
            f"/internal/v1/nodes/{node_id}/fail",
            json={
                "workerId": worker_id,
                "fencingToken": fencing_token,
                "error": error,
                "retryable": retryable,
            },
        )

    def prepare_tool_call(
        self,
        *,
        node_id: str,
        worker_id: str,
        fencing_token: int,
        call_key: str,
        tool_name: str,
        request_hash: str,
        idempotent: bool,
    ) -> ToolPreparation:
        path = "/internal/v1/tool-calls:prepare"
        response = self._request(
            "POST",
            path,
            json={
                "nodeId": node_id,
                "workerId": worker_id,
                "fencingToken": fencing_token,
                "callKey": call_key,
                "toolName": tool_name,
                "requestHash": request_hash,
                "idempotent": idempotent,
            },
        )
        if response is None:
            raise ControlPlaneResponseError("tool prepare unexpectedly returned 204")
        return ToolPreparation.from_dict(self._json_object(response, "POST", path))

    def complete_tool_call(
        self,
        call_id: str,
        *,
        node_id: str,
        worker_id: str,
        fencing_token: int,
        result: str,
    ) -> None:
        self._request(
            "POST",
            f"/internal/v1/tool-calls/{call_id}/complete",
            json={
                "nodeId": node_id,
                "workerId": worker_id,
                "fencingToken": fencing_token,
                "result": result,
            },
        )

    def _request(self, method: str, path: str, **kwargs: Any) -> httpx.Response | None:
        try:
            response = self._client.request(method, path, **kwargs)
        except httpx.HTTPError as exc:
            raise ControlPlaneTransportError(f"{method} {path} failed: {exc}") from exc

        if 200 <= response.status_code < 300:
            return None if response.status_code == 204 else response

        body = response.text[:2000]
        message = f"{method} {path} returned HTTP {response.status_code}: {body}"
        error_type = (
            LeaseConflictError
            if response.status_code == 409
            else AuthenticationError
            if response.status_code in {401, 403}
            else ControlPlaneAPIError
        )
        raise error_type(
            message,
            status_code=response.status_code,
            method=method,
            path=path,
            response_body=body,
        )

    @staticmethod
    def _json_object(response: httpx.Response, method: str, path: str) -> dict[str, Any]:
        try:
            data = response.json()
        except ValueError as exc:
            raise ControlPlaneResponseError(f"{method} {path} returned invalid JSON") from exc
        if not isinstance(data, dict):
            raise ControlPlaneResponseError(f"{method} {path} must return a JSON object")
        return data
