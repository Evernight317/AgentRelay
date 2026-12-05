from __future__ import annotations

import httpx
import pytest
import respx

from agentrelay_worker.client import ControlPlaneClient
from agentrelay_worker.errors import (
    AuthenticationError,
    ControlPlaneResponseError,
    ControlPlaneTransportError,
    LeaseConflictError,
)


CLAIM_JSON = {
    "nodeId": "node-1",
    "taskId": "task-1",
    "nodeKey": "main",
    "nodeType": "demo",
    "payload": "{}",
    "dependencies": [],
    "checkpoint": None,
    "fencingToken": 7,
    "attempt": 2,
    "maxAttempts": 3,
    "leaseExpiresAt": "2026-12-06T00:00:30Z",
}


@respx.mock
def test_claim_204_and_success_use_exact_contract() -> None:
    route = respx.post("http://cp/internal/v1/claims").mock(
        side_effect=[httpx.Response(204), httpx.Response(200, json=CLAIM_JSON)]
    )
    with ControlPlaneClient("http://cp", "secret") as client:
        assert client.claim("worker-01", ["demo", "openai"], 30) is None
        claim = client.claim("worker-01", ["demo", "openai"], 30)

    assert claim is not None
    assert claim.node_id == "node-1"
    assert claim.fencing_token == 7
    assert route.call_count == 2
    for call in route.calls:
        assert call.request.headers["X-Worker-Token"] == "secret"
        assert call.request.content == (
            b'{"workerId":"worker-01","supportedTypes":["demo","openai"],"leaseSeconds":30}'
        )


@respx.mock
def test_lease_result_and_failure_requests_accept_204() -> None:
    heartbeat = respx.post("http://cp/internal/v1/leases/node-1/heartbeat").respond(204)
    checkpoint = respx.put("http://cp/internal/v1/nodes/node-1/checkpoint").respond(204)
    complete = respx.post("http://cp/internal/v1/nodes/node-1/complete").respond(204)
    fail = respx.post("http://cp/internal/v1/nodes/node-1/fail").respond(204)
    with ControlPlaneClient("http://cp", "secret") as client:
        client.heartbeat("node-1", "worker-01", 7, 30)
        client.checkpoint("node-1", "worker-01", 7, '{"step":2}', True)
        client.complete("node-1", "worker-01", 7, '{"answer":"ok"}')
        client.fail("node-1", "worker-01", 7, "temporary error", True)

    assert heartbeat.calls[0].request.headers["X-Worker-Token"] == "secret"
    assert heartbeat.calls[0].request.content == (
        b'{"workerId":"worker-01","fencingToken":7,"leaseSeconds":30}'
    )
    assert checkpoint.calls[0].request.content == (
        b'{"workerId":"worker-01","fencingToken":7,"checkpoint":"{\\"step\\":2}",'
        b'"awaitingApproval":true}'
    )
    assert complete.calls[0].request.content == (
        b'{"workerId":"worker-01","fencingToken":7,"result":"{\\"answer\\":\\"ok\\"}"}'
    )
    assert fail.calls[0].request.content == (
        b'{"workerId":"worker-01","fencingToken":7,"error":"temporary error","retryable":true}'
    )


@respx.mock
def test_tool_prepare_and_complete_use_exact_contract() -> None:
    prepare = respx.post("http://cp/internal/v1/tool-calls:prepare").respond(
        200,
        json={
            "callId": "call-1",
            "shouldExecute": True,
            "status": "PREPARED",
            "result": None,
        },
    )
    complete = respx.post("http://cp/internal/v1/tool-calls/call-1/complete").respond(204)
    with ControlPlaneClient("http://cp", "secret") as client:
        result = client.prepare_tool_call(
            node_id="node-1",
            worker_id="worker-01",
            fencing_token=7,
            call_key="write-report",
            tool_name="file.write",
            request_hash="a" * 64,
            idempotent=True,
        )
        client.complete_tool_call(
            "call-1", node_id="node-1", worker_id="worker-01", fencing_token=7, result="{}"
        )

    assert result.call_id == "call-1"
    assert result.should_execute is True
    assert prepare.calls[0].request.content == (
        b'{"nodeId":"node-1","workerId":"worker-01","fencingToken":7,'
        b'"callKey":"write-report","toolName":"file.write","requestHash":"'
        + b"a" * 64
        + b'","idempotent":true}'
    )
    assert complete.calls[0].request.content == (
        b'{"nodeId":"node-1","workerId":"worker-01","fencingToken":7,"result":"{}"}'
    )


@respx.mock
@pytest.mark.parametrize("method,path", [("POST", "/internal/v1/claims")])
def test_409_has_specific_exception(method: str, path: str) -> None:
    respx.request(method, "http://cp" + path).respond(409, text="stale fencing token")
    with ControlPlaneClient("http://cp", "secret") as client:
        with pytest.raises(LeaseConflictError) as caught:
            client.claim("worker-01", ["demo"], 30)
    assert caught.value.status_code == 409
    assert caught.value.response_body == "stale fencing token"


@respx.mock
def test_401_and_invalid_success_json_have_distinct_exceptions() -> None:
    route = respx.post("http://cp/internal/v1/claims")
    route.mock(side_effect=[httpx.Response(401), httpx.Response(200, text="not-json")])
    with ControlPlaneClient("http://cp", "secret") as client:
        with pytest.raises(AuthenticationError):
            client.claim("worker-01", ["demo"], 30)
        with pytest.raises(ControlPlaneResponseError):
            client.claim("worker-01", ["demo"], 30)


def test_transport_error_is_wrapped() -> None:
    def fail(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("offline", request=request)

    with ControlPlaneClient(
        "http://cp", "secret", transport=httpx.MockTransport(fail)
    ) as client:
        with pytest.raises(ControlPlaneTransportError):
            client.claim("worker-01", ["demo"], 30)
