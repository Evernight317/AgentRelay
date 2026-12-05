from __future__ import annotations

import json
import logging

from opentelemetry import trace
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import SimpleSpanProcessor
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter

from agentrelay_worker.logging_utils import JsonFormatter
from agentrelay_worker.telemetry import (
    configure_telemetry,
    current_trace_fields,
    set_worker_span_attributes,
    worker_span,
)


def test_telemetry_is_disabled_without_endpoint(monkeypatch) -> None:
    monkeypatch.delenv("OTEL_EXPORTER_OTLP_ENDPOINT", raising=False)
    assert configure_telemetry("worker-test") is False


def test_worker_span_exports_attributes_and_log_correlation() -> None:
    exporter = InMemorySpanExporter()
    provider = TracerProvider()
    provider.add_span_processor(SimpleSpanProcessor(exporter))
    trace.set_tracer_provider(provider)

    record = logging.LogRecord("test", logging.INFO, __file__, 1, "hello", (), None)
    with worker_span("agentrelay.test"):
        set_worker_span_attributes({"agentrelay.task_id": "task-1", "agentrelay.attempt": 2})
        fields = current_trace_fields()
        log = json.loads(JsonFormatter().format(record))

    assert len(fields["traceId"]) == 32
    assert len(fields["spanId"]) == 16
    assert log["traceId"] == fields["traceId"]
    spans = exporter.get_finished_spans()
    assert len(spans) == 1
    assert spans[0].attributes["agentrelay.task_id"] == "task-1"
    assert spans[0].attributes["agentrelay.attempt"] == 2
