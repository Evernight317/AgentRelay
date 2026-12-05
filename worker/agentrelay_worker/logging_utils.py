"""Small JSON-lines logging setup without third-party dependencies."""

from __future__ import annotations

import json
import logging
from datetime import datetime, timezone
from typing import Any

from .telemetry import current_trace_fields


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        payload: dict[str, Any] = {
            "timestamp": datetime.now(timezone.utc).isoformat(),
            "level": record.levelname,
            "logger": record.name,
            "message": record.getMessage(),
        }
        payload.update(current_trace_fields())
        fields = getattr(record, "event_fields", None)
        if isinstance(fields, dict):
            payload.update(fields)
        if record.exc_info:
            payload["exception"] = self.formatException(record.exc_info)
        return json.dumps(payload, ensure_ascii=False, default=str)


def configure_logging(level: str = "INFO") -> None:
    root = logging.getLogger()
    root.handlers.clear()
    handler = logging.StreamHandler()
    handler.setFormatter(JsonFormatter())
    root.addHandler(handler)
    root.setLevel(level.upper())
    # Poll/heartbeat request logs otherwise drown the structured lifecycle events.
    # AgentRelay's own logger still honors LOG_LEVEL; use explicit HTTP debugging
    # configuration only when diagnosing a transport problem.
    for noisy_logger in ("httpx", "httpcore", "pika"):
        logging.getLogger(noisy_logger).setLevel(logging.WARNING)


def log_event(
    logger: logging.Logger, level: int, event: str, **fields: Any
) -> None:
    logger.log(level, event, extra={"event_fields": {"event": event, **fields}})
