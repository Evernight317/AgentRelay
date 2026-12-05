from __future__ import annotations

import pytest

from agentrelay_worker.config import WorkerConfig
from agentrelay_worker.errors import ConfigurationError
from agentrelay_worker.main import build_executor_registry


BASE = {
    "CONTROL_PLANE_URL": "http://localhost:8080/",
    "WORKER_TOKEN": "secret",
    "WORKER_ID": "worker-01",
}


def test_environment_configuration_and_openai_settings() -> None:
    config = WorkerConfig.from_env(
        BASE
        | {
            "SUPPORTED_TYPES": "demo, openai,demo",
            "POLL_INTERVAL": "0.25",
            "LEASE_SECONDS": "45",
            "HEARTBEAT_INTERVAL": "5",
            "DEMO_STEP_DELAY": "0",
            "WORKER_WORK_DIR": "sandbox",
            "OPENAI_API_KEY": "key",
            "OPENAI_BASE_URL": "http://localhost:9000/v1/",
            "OPENAI_MODEL": "model-x",
        }
    )
    assert config.control_plane_url == "http://localhost:8080"
    assert config.supported_types == ("demo", "openai")
    assert config.poll_interval == 0.25
    assert config.lease_seconds == 45
    assert config.heartbeat_interval == 5
    assert config.demo_step_delay == 0
    assert config.openai_settings is not None
    assert config.openai_settings.base_url == "http://localhost:9000/v1"
    registry = build_executor_registry(config)
    assert registry.supported_types == ("demo", "openai")
    registry.close()


def test_default_does_not_register_or_simulate_openai() -> None:
    config = WorkerConfig.from_env(BASE)
    assert config.supported_types == ("demo",)
    assert config.openai_settings is None
    registry = build_executor_registry(config)
    assert registry.supported_types == ("demo",)


@pytest.mark.parametrize(
    "override",
    [
        {"SUPPORTED_TYPES": " , "},
        {"HEARTBEAT_INTERVAL": "30", "LEASE_SECONDS": "30"},
        {"POLL_INTERVAL": "nope"},
        {"DEMO_STEP_DELAY": "-1"},
    ],
)
def test_invalid_environment_is_rejected(override: dict[str, str]) -> None:
    with pytest.raises(ConfigurationError):
        WorkerConfig.from_env(BASE | override)


def test_openai_type_requires_all_three_settings() -> None:
    with pytest.raises(ConfigurationError, match="no LLM call is simulated"):
        build_executor_registry(
            WorkerConfig.from_env(
                BASE
                | {
                    "SUPPORTED_TYPES": "openai",
                    "OPENAI_API_KEY": "key",
                    "OPENAI_BASE_URL": "http://llm/v1",
                }
            )
        )
