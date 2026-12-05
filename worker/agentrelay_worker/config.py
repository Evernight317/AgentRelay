"""Environment-based worker configuration."""

from __future__ import annotations

import os
import socket
from dataclasses import dataclass
from pathlib import Path
from typing import Mapping
from urllib.parse import urlparse

from .errors import ConfigurationError


@dataclass(frozen=True, slots=True)
class OpenAISettings:
    api_key: str
    base_url: str
    model: str


@dataclass(frozen=True, slots=True)
class WorkerConfig:
    control_plane_url: str
    worker_token: str
    worker_id: str
    supported_types: tuple[str, ...]
    poll_interval: float
    lease_seconds: int
    heartbeat_interval: float
    demo_step_delay: float
    work_dir: Path
    openai_api_key: str | None = None
    openai_base_url: str | None = None
    openai_model: str | None = None
    rabbitmq_url: str | None = None
    rabbitmq_queue: str = "agentrelay.node.ready"

    @classmethod
    def from_env(cls, environ: Mapping[str, str] | None = None) -> "WorkerConfig":
        env = os.environ if environ is None else environ
        url = _required(env, "CONTROL_PLANE_URL").rstrip("/")
        parsed_url = urlparse(url)
        if parsed_url.scheme not in {"http", "https"} or not parsed_url.netloc:
            raise ConfigurationError("CONTROL_PLANE_URL must be an absolute HTTP(S) URL")

        supported = tuple(
            dict.fromkeys(
                item.strip()
                for item in env.get("SUPPORTED_TYPES", "demo").split(",")
                if item.strip()
            )
        )
        if not supported:
            raise ConfigurationError("SUPPORTED_TYPES must contain at least one node type")

        lease_seconds = _integer(env, "LEASE_SECONDS", 30, minimum=1)
        heartbeat_interval = _number(env, "HEARTBEAT_INTERVAL", 10.0, minimum=0.001)
        if heartbeat_interval >= lease_seconds:
            raise ConfigurationError("HEARTBEAT_INTERVAL must be smaller than LEASE_SECONDS")

        return cls(
            control_plane_url=url,
            worker_token=_required(env, "WORKER_TOKEN"),
            worker_id=env.get("WORKER_ID", "").strip() or socket.gethostname() or "worker",
            supported_types=supported,
            poll_interval=_number(env, "POLL_INTERVAL", 1.0, minimum=0.0),
            lease_seconds=lease_seconds,
            heartbeat_interval=heartbeat_interval,
            demo_step_delay=_number(env, "DEMO_STEP_DELAY", 0.2, minimum=0.0),
            work_dir=Path(env.get("WORKER_WORK_DIR", "agentrelay-work")),
            openai_api_key=_optional(env, "OPENAI_API_KEY"),
            openai_base_url=_optional(env, "OPENAI_BASE_URL"),
            openai_model=_optional(env, "OPENAI_MODEL"),
            rabbitmq_url=_optional(env, "RABBITMQ_URL"),
            rabbitmq_queue=env.get("RABBITMQ_QUEUE", "").strip()
            or "agentrelay.node.ready",
        )

    @property
    def openai_settings(self) -> OpenAISettings | None:
        values = (self.openai_api_key, self.openai_base_url, self.openai_model)
        if all(values):
            return OpenAISettings(
                api_key=self.openai_api_key or "",
                base_url=(self.openai_base_url or "").rstrip("/"),
                model=self.openai_model or "",
            )
        return None


def _required(env: Mapping[str, str], name: str) -> str:
    value = env.get(name, "").strip()
    if not value:
        raise ConfigurationError(f"{name} is required")
    return value


def _optional(env: Mapping[str, str], name: str) -> str | None:
    return env.get(name, "").strip() or None


def _number(
    env: Mapping[str, str], name: str, default: float, *, minimum: float
) -> float:
    raw = env.get(name)
    try:
        value = default if raw is None or not raw.strip() else float(raw)
    except ValueError as exc:
        raise ConfigurationError(f"{name} must be a number") from exc
    if value < minimum:
        raise ConfigurationError(f"{name} must be >= {minimum}")
    return value


def _integer(
    env: Mapping[str, str], name: str, default: int, *, minimum: int
) -> int:
    raw = env.get(name)
    try:
        value = default if raw is None or not raw.strip() else int(raw)
    except ValueError as exc:
        raise ConfigurationError(f"{name} must be an integer") from exc
    if value < minimum:
        raise ConfigurationError(f"{name} must be >= {minimum}")
    return value
