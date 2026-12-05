from __future__ import annotations

import json
import threading
import time

import httpx
import respx

from agentrelay_worker.client import ControlPlaneClient
from agentrelay_worker.errors import LeaseConflictError, RetryableExecutionError
from agentrelay_worker.executors.base import Executor, ExecutorRegistry
from agentrelay_worker.executors.demo import DemoExecutor
from agentrelay_worker.worker import Worker


def claim_json(claim) -> dict:
    return {
        "nodeId": claim.node_id,
        "taskId": claim.task_id,
        "nodeKey": claim.node_key,
        "nodeType": claim.node_type,
        "payload": claim.payload,
        "dependencies": claim.dependencies,
        "checkpoint": claim.checkpoint,
        "fencingToken": claim.fencing_token,
        "attempt": claim.attempt,
        "maxAttempts": claim.max_attempts,
        "leaseExpiresAt": claim.lease_expires_at,
    }


def registry_for(executor: Executor) -> ExecutorRegistry:
    registry = ExecutorRegistry()
    registry.register(executor)
    return registry


@respx.mock
def test_claim_204_does_not_execute(worker_config) -> None:
    respx.post("http://cp/internal/v1/claims").respond(204)
    with ControlPlaneClient("http://cp", "secret") as client:
        worker = Worker(client, worker_config, ExecutorRegistry())
        assert worker.run_once() is False


@respx.mock
def test_heartbeat_runs_in_independent_thread(worker_config, make_claim) -> None:
    heartbeat_seen = threading.Event()

    class WaitingExecutor(Executor):
        node_type = "demo"

        def execute(self, claim, context) -> str:
            assert heartbeat_seen.wait(1), "heartbeat did not run while executor was blocked"
            return '{"ok":true}'

    respx.post("http://cp/internal/v1/claims").respond(200, json=claim_json(make_claim()))

    def heartbeat(request: httpx.Request) -> httpx.Response:
        heartbeat_seen.set()
        return httpx.Response(204)

    heartbeat_route = respx.post("http://cp/internal/v1/leases/node-1/heartbeat").mock(
        side_effect=heartbeat
    )
    complete = respx.post("http://cp/internal/v1/nodes/node-1/complete").respond(204)
    fail = respx.post("http://cp/internal/v1/nodes/node-1/fail").respond(204)
    with ControlPlaneClient("http://cp", "secret") as client:
        assert Worker(client, worker_config, registry_for(WaitingExecutor())).run_once()
    assert heartbeat_route.called
    assert complete.called
    assert not fail.called


@respx.mock
def test_stale_lease_409_wakes_executor_and_submits_nothing(worker_config, make_claim) -> None:
    stopped = threading.Event()

    class SleepingExecutor(Executor):
        node_type = "demo"

        def execute(self, claim, context) -> str:
            try:
                context.sleep(30)
            except LeaseConflictError:
                stopped.set()
                raise
            return '{"shouldNot":"happen"}'

    respx.post("http://cp/internal/v1/claims").respond(200, json=claim_json(make_claim()))
    heartbeat = respx.post("http://cp/internal/v1/leases/node-1/heartbeat").respond(
        409, text="old fencing token"
    )
    complete = respx.post("http://cp/internal/v1/nodes/node-1/complete").respond(204)
    fail = respx.post("http://cp/internal/v1/nodes/node-1/fail").respond(204)

    started = time.monotonic()
    with ControlPlaneClient("http://cp", "secret") as client:
        assert Worker(client, worker_config, registry_for(SleepingExecutor())).run_once()
    assert time.monotonic() - started < 2
    assert stopped.is_set()
    assert heartbeat.called
    assert not complete.called
    assert not fail.called


@respx.mock
def test_checkpoint_409_stops_without_complete_or_fail(worker_config, make_claim) -> None:
    class CheckpointExecutor(Executor):
        node_type = "demo"

        def execute(self, claim, context) -> str:
            context.checkpoint('{"step":1}')
            return '{"shouldNot":"happen"}'

    respx.post("http://cp/internal/v1/claims").respond(200, json=claim_json(make_claim()))
    checkpoint = respx.put("http://cp/internal/v1/nodes/node-1/checkpoint").respond(409)
    complete = respx.post("http://cp/internal/v1/nodes/node-1/complete").respond(204)
    fail = respx.post("http://cp/internal/v1/nodes/node-1/fail").respond(204)
    with ControlPlaneClient("http://cp", "secret") as client:
        Worker(client, worker_config, registry_for(CheckpointExecutor())).run_once()
    assert checkpoint.called
    assert not complete.called
    assert not fail.called


@respx.mock
def test_retryable_executor_error_is_reported(worker_config, make_claim) -> None:
    class FailingExecutor(Executor):
        node_type = "demo"

        def execute(self, claim, context) -> str:
            raise RetryableExecutionError("temporary error")

    respx.post("http://cp/internal/v1/claims").respond(200, json=claim_json(make_claim()))
    fail = respx.post("http://cp/internal/v1/nodes/node-1/fail").respond(204)
    complete = respx.post("http://cp/internal/v1/nodes/node-1/complete").respond(204)
    with ControlPlaneClient("http://cp", "secret") as client:
        Worker(client, worker_config, registry_for(FailingExecutor())).run_once()
    assert not complete.called
    body = json.loads(fail.calls[0].request.content)
    assert body == {
        "workerId": "worker-test",
        "fencingToken": 1,
        "error": "temporary error",
        "retryable": True,
    }


@respx.mock
def test_approval_checkpoint_has_no_result_or_failure_submission(worker_config, make_claim) -> None:
    claim = make_claim(payload='{"input":"hello","await_approval":true}')
    respx.post("http://cp/internal/v1/claims").respond(200, json=claim_json(claim))
    checkpoint = respx.put("http://cp/internal/v1/nodes/node-1/checkpoint").respond(204)
    complete = respx.post("http://cp/internal/v1/nodes/node-1/complete").respond(204)
    fail = respx.post("http://cp/internal/v1/nodes/node-1/fail").respond(204)
    with ControlPlaneClient("http://cp", "secret") as client:
        Worker(client, worker_config, registry_for(DemoExecutor(0))).run_once()

    assert checkpoint.call_count == 2
    last = json.loads(checkpoint.calls[-1].request.content)
    assert last["awaitingApproval"] is True
    assert json.loads(last["checkpoint"])["nextStep"] == 1
    assert not complete.called
    assert not fail.called
