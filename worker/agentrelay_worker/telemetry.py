"""Optional OpenTelemetry setup and no-op tracing helpers.

The base worker stays lightweight. Installing ``.[telemetry]`` and setting
OTEL_EXPORTER_OTLP_ENDPOINT enables OTLP export and httpx instrumentation.
"""
from __future__ import annotations

import os
from contextlib import contextmanager
from typing import Any, Iterator, Mapping

from .errors import ConfigurationError


def configure_telemetry(worker_id: str) -> bool:
    """Configure OTLP/HTTP when explicitly enabled; return whether it is active."""
    endpoint = os.getenv("OTEL_EXPORTER_OTLP_ENDPOINT", "").strip()
    if not endpoint:
        return False
    try:
        from opentelemetry import trace
        from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter
        from opentelemetry.instrumentation.httpx import HTTPXClientInstrumentor
        from opentelemetry.sdk.resources import Resource
        from opentelemetry.sdk.trace import TracerProvider
        from opentelemetry.sdk.trace.export import BatchSpanProcessor
    except ImportError as exc:
        raise ConfigurationError(
            "OTEL_EXPORTER_OTLP_ENDPOINT is set; install worker with .[telemetry]"
        ) from exc

    provider = TracerProvider(resource=Resource.create({
        "service.name": "agentrelay-worker",
        "service.instance.id": worker_id,
    }))
    provider.add_span_processor(BatchSpanProcessor(OTLPSpanExporter()))
    trace.set_tracer_provider(provider)
    HTTPXClientInstrumentor().instrument()
    return True


@contextmanager
def worker_span(name: str) -> Iterator[None]:
    """Create a span when telemetry API is available, otherwise run unchanged."""
    try:
        from opentelemetry import trace
    except ImportError:
        yield None
        return
    with trace.get_tracer("agentrelay.worker").start_as_current_span(name):
        yield None


def set_worker_span_attributes(attributes: Mapping[str, Any]) -> None:
    try:
        from opentelemetry import trace
    except ImportError:
        return
    trace.get_current_span().set_attributes(attributes)


def current_trace_fields() -> dict[str, str]:
    """Return valid W3C trace/span IDs for JSON logs, or an empty mapping."""
    try:
        from opentelemetry import trace
    except ImportError:
        return {}
    context = trace.get_current_span().get_span_context()
    if context is None or not context.is_valid:
        return {}
    return {"traceId": f"{context.trace_id:032x}", "spanId": f"{context.span_id:016x}"}
