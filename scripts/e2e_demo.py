#!/usr/bin/env python3
"""Exercise AgentRelay through its public HTTP API.

The control plane and at least one worker must already be running. No model API
key is required: scenarios use the deterministic demo executor.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid
from typing import Any

TERMINAL = {"SUCCEEDED", "FAILED", "CANCELLED"}


class Api:
    def __init__(self, base_url: str, api_key: str) -> None:
        self.base_url = base_url.rstrip("/")
        self.api_key = api_key

    def call(
        self, method: str, path: str, body: Any = None,
        idempotency_key: str | None = None,
    ) -> Any:
        headers = {"X-API-Key": self.api_key, "Accept": "application/json"}
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        if idempotency_key:
            headers["Idempotency-Key"] = idempotency_key
        request = urllib.request.Request(
            self.base_url + path, data=data, headers=headers, method=method,
        )
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                raw = response.read()
                return json.loads(raw) if raw else None
        except urllib.error.HTTPError as error:
            raise RuntimeError(
                f"{method} {path} -> {error.code}: {error.read().decode(errors='replace')}"
            ) from error


def node(key: str, deps: list[str] | None = None, **payload: Any) -> dict[str, Any]:
    return {
        "key": key, "type": "demo", "payload": payload,
        "dependsOn": deps or [], "maxAttempts": 3,
    }


def scenario_definition(name: str) -> dict[str, Any]:
    if name == "basic":
        nodes = [node("main", message="hello-agentrelay", steps=3)]
    elif name == "retry":
        nodes = [node("main", message="retry-demo", steps=3, fail_once=True)]
    elif name == "approval":
        nodes = [node("main", message="approval-demo", steps=3, await_approval=True)]
    elif name == "dag":
        nodes = [
            node("prepare", message="prepare", steps=3),
            node("left", ["prepare"], message="left", steps=3),
            node("right", ["prepare"], message="right", steps=3),
            node("join", ["left", "right"], message="join", steps=3),
        ]
    else:
        raise ValueError(name)
    return {"goal": f"AgentRelay {name} end-to-end demo", "nodes": nodes}


def get_task(api: Api, task_id: str) -> dict[str, Any]:
    return api.call("GET", f"/api/v1/tasks/{task_id}")


def wait_for(api: Api, task_id: str, predicate, timeout: float) -> dict[str, Any]:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        task = get_task(api, task_id)
        if predicate(task):
            return task
        time.sleep(0.2)
    raise TimeoutError(f"condition not met within {timeout}s: {get_task(api, task_id)}")


def events(api: Api, task_id: str) -> list[dict[str, Any]]:
    result = api.call("GET", f"/api/v1/tasks/{task_id}/events?after=0&limit=500")
    return result["events"] if isinstance(result, dict) and "events" in result else result


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--scenario", choices=["basic", "retry", "approval", "dag"], default="basic")
    parser.add_argument("--url", default=os.getenv("CONTROL_PLANE_URL", "http://localhost:8080"))
    parser.add_argument("--api-key", default=os.getenv("API_KEY", "dev-api-key"))
    parser.add_argument("--timeout", type=float, default=90)
    args = parser.parse_args()

    api = Api(args.url, args.api_key)
    key = f"e2e-{args.scenario}-{uuid.uuid4().hex}"
    created = api.call("POST", "/api/v1/tasks", scenario_definition(args.scenario), key)
    task_id = created.get("id", created.get("taskId"))
    print(f"created task {task_id}; scenario={args.scenario}; idempotency={key}")

    if args.scenario == "approval":
        waiting = wait_for(
            api, task_id,
            lambda t: any(n["status"] == "WAITING_APPROVAL" for n in t["nodes"]),
            args.timeout,
        )
        node_id = next(n["id"] for n in waiting["nodes"] if n["status"] == "WAITING_APPROVAL")
        api.call(
            "POST", f"/api/v1/tasks/{task_id}/nodes/{node_id}/approval",
            {"approved": True, "comment": "approved by e2e demo"},
        )
        print(f"approved node {node_id}")

    final = wait_for(api, task_id, lambda t: t["status"] in TERMINAL, args.timeout)
    task_events = events(api, task_id)
    sequences = [int(e.get("eventSequence", e.get("sequence"))) for e in task_events]
    assert sequences == sorted(sequences), sequences
    assert len(sequences) == len(set(sequences)), sequences
    assert len(sequences) == 0 or sequences == list(range(1, sequences[-1] + 1)), sequences
    print(json.dumps({
        "taskId": task_id,
        "status": final["status"],
        "eventCount": len(sequences),
        "lastEventSequence": sequences[-1] if sequences else 0,
        "nodes": [{"key": n["key"], "status": n["status"], "attempts": n["attempts"]} for n in final["nodes"]],
    }, ensure_ascii=False, indent=2))
    return 0 if final["status"] == "SUCCEEDED" else 1


if __name__ == "__main__":
    sys.exit(main())
