from __future__ import annotations

from pathlib import Path
from typing import Any

import pytest

from agentrelay_worker.config import WorkerConfig
from agentrelay_worker.models import Claim


@pytest.fixture
def make_claim():
    def factory(**overrides: Any) -> Claim:
        values: dict[str, Any] = {
            "node_id": "node-1",
            "task_id": "task-1",
            "node_key": "main",
            "node_type": "demo",
            "payload": '{"input":"hello"}',
            "dependencies": [],
            "checkpoint": None,
            "fencing_token": 1,
            "attempt": 1,
            "max_attempts": 3,
            "lease_expires_at": "2026-12-06T00:00:30Z",
        }
        values.update(overrides)
        return Claim(**values)

    return factory


@pytest.fixture
def worker_config(tmp_path: Path) -> WorkerConfig:
    return WorkerConfig(
        control_plane_url="http://cp",
        worker_token="secret",
        worker_id="worker-test",
        supported_types=("demo",),
        poll_interval=0.01,
        lease_seconds=30,
        heartbeat_interval=0.01,
        demo_step_delay=0,
        work_dir=tmp_path,
    )
