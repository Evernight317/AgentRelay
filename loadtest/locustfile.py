"""Load AgentRelay's public API without inventing performance results.

Run against a disposable environment:
  locust -f loadtest/locustfile.py --host http://localhost:8080 \
    --users 20 --spawn-rate 5 --run-time 2m --headless \
    --csv loadtest/results/api
"""
from __future__ import annotations

import os
import uuid

from locust import HttpUser, between, task


class TaskUser(HttpUser):
    wait_time = between(0.1, 0.5)

    def on_start(self) -> None:
        self.api_key = os.getenv("API_KEY", "dev-api-key")

    @task(3)
    def create_and_read(self) -> None:
        key = uuid.uuid4().hex
        headers = {"X-API-Key": self.api_key, "Idempotency-Key": key}
        payload = {
            "goal": "Load-test deterministic execution",
            "nodes": [{
                "key": "main",
                "type": "demo",
                "payload": {"message": "load-test", "steps": 3},
                "dependsOn": [],
                "maxAttempts": 3,
            }],
        }
        with self.client.post(
            "/api/v1/tasks", json=payload, headers=headers,
            name="POST /api/v1/tasks", catch_response=True,
        ) as response:
            if response.status_code not in (200, 201, 202):
                response.failure(f"create failed: {response.status_code} {response.text[:200]}")
                return
            task_id = response.json()["id"]
            response.success()
        self.client.get(
            f"/api/v1/tasks/{task_id}", headers={"X-API-Key": self.api_key},
            name="GET /api/v1/tasks/{id}",
        )

    @task(1)
    def health(self) -> None:
        self.client.get("/actuator/health", name="GET /actuator/health")
