"""Console entry point for ``python -m agentrelay_worker.main``."""

from __future__ import annotations

import logging
import os
import signal

from .client import ControlPlaneClient
from .config import WorkerConfig
from .errors import ConfigurationError
from .executors import DemoExecutor, ExecutorRegistry, OpenAIExecutor
from .logging_utils import configure_logging, log_event
from .rabbit import RabbitWakeListener, build_rabbit_listener
from .telemetry import configure_telemetry
from .worker import Worker

logger = logging.getLogger(__name__)


def build_executor_registry(config: WorkerConfig) -> ExecutorRegistry:
    registry = ExecutorRegistry()
    for node_type in config.supported_types:
        if node_type == "demo":
            registry.register(DemoExecutor(config.demo_step_delay))
        elif node_type == "openai":
            settings = config.openai_settings
            if settings is None:
                raise ConfigurationError(
                    "openai support requires OPENAI_API_KEY, OPENAI_BASE_URL and OPENAI_MODEL; "
                    "no LLM call is simulated when they are absent"
                )
            registry.register(
                OpenAIExecutor(
                    api_key=settings.api_key,
                    base_url=settings.base_url,
                    model=settings.model,
                )
            )
        else:
            raise ConfigurationError(f"no built-in executor for SUPPORTED_TYPES entry {node_type!r}")
    return registry


def main() -> int:
    configure_logging(os.environ.get("LOG_LEVEL", "INFO"))
    try:
        config = WorkerConfig.from_env()
        configure_telemetry(config.worker_id)
        executors = build_executor_registry(config)
    except ConfigurationError as exc:
        log_event(logger, logging.ERROR, "configuration_error", error=str(exc))
        return 2

    worker: Worker | None = None
    listener: RabbitWakeListener | None = None
    try:
        with ControlPlaneClient(config.control_plane_url, config.worker_token) as client:
            worker = Worker(client, config, executors)
            listener = build_rabbit_listener(config, worker.wake)
            if listener is not None:
                listener.start()

            def handle_signal(signum: int, _frame: object) -> None:
                log_event(logger, logging.INFO, "shutdown_signal", signal=signum)
                assert worker is not None
                worker.request_stop()

            signal.signal(signal.SIGINT, handle_signal)
            signal.signal(signal.SIGTERM, handle_signal)
            worker.run_forever()
            return 0
    except ConfigurationError as exc:
        log_event(logger, logging.ERROR, "configuration_error", error=str(exc))
        return 2
    finally:
        if listener is not None:
            listener.stop()
        executors.close()


if __name__ == "__main__":
    raise SystemExit(main())
