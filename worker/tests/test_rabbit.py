from __future__ import annotations

import importlib
import threading
import time
from dataclasses import replace
from types import SimpleNamespace
from unittest.mock import MagicMock, Mock

import pytest

from agentrelay_worker.config import WorkerConfig
from agentrelay_worker.errors import ConfigurationError
from agentrelay_worker.rabbit import RabbitWakeListener, build_rabbit_listener


BASE_ENV = {
    "CONTROL_PLANE_URL": "http://cp",
    "WORKER_TOKEN": "secret",
    "WORKER_ID": "worker-01",
}


def test_no_rabbit_url_disables_listener_without_loading_pika(monkeypatch) -> None:
    config = WorkerConfig.from_env(BASE_ENV)
    loader = Mock(side_effect=AssertionError("pika must not be loaded"))
    monkeypatch.setattr("agentrelay_worker.rabbit._load_pika", loader)
    assert config.rabbitmq_url is None
    assert config.rabbitmq_queue == "agentrelay.node.ready"
    assert build_rabbit_listener(config, Mock()) is None
    loader.assert_not_called()


def test_rabbit_environment_selects_url_and_queue() -> None:
    config = WorkerConfig.from_env(
        BASE_ENV
        | {
            "RABBITMQ_URL": "amqp://user:password@rabbit:5672/%2f",
            "RABBITMQ_QUEUE": "custom.ready",
        }
    )
    wake = Mock()
    listener = build_rabbit_listener(config, wake)
    assert isinstance(listener, RabbitWakeListener)
    assert listener._queue == "custom.ready"
    assert listener._wake is wake


def test_callback_acknowledges_before_wake_and_never_executes_payload() -> None:
    events: list[str] = []
    channel = Mock()
    channel.basic_ack.side_effect=lambda **_kwargs: events.append("ack")
    wake = Mock(side_effect=lambda: events.append("wake"))
    listener = RabbitWakeListener("amqp://unused", "agentrelay.node.ready", wake)

    listener._on_message(
        channel,
        SimpleNamespace(delivery_tag=42),
        SimpleNamespace(message_id="duplicate-safe"),
        b'{"nodeId":"message-must-not-be-executed"}',
    )

    assert events == ["ack", "wake"]
    channel.basic_ack.assert_called_once_with(delivery_tag=42)


def test_duplicate_messages_only_wake_and_do_not_call_run_once() -> None:
    worker = Mock()
    listener = RabbitWakeListener("amqp://unused", "agentrelay.node.ready", worker.wake)
    channel = Mock()
    method = SimpleNamespace(delivery_tag=1)
    body = b'{"nodeId":"same-node"}'

    listener._on_message(channel, method, None, body)
    listener._on_message(channel, method, None, body)

    assert channel.basic_ack.call_count == 2
    assert worker.wake.call_count == 2
    worker.run_once.assert_not_called()
    worker._run_once.assert_not_called()


def test_wakeup_interrupts_long_empty_poll(worker_config) -> None:
    config = replace(worker_config, poll_interval=30)
    client = Mock()
    first_claim = threading.Event()
    second_claim = threading.Event()
    count = 0
    count_lock = threading.Lock()

    def empty_claim(*_args) -> None:
        nonlocal count
        with count_lock:
            count += 1
            current = count
        if current == 1:
            first_claim.set()
        if current == 2:
            second_claim.set()
        return None

    client.claim.side_effect = empty_claim
    from agentrelay_worker.executors.base import ExecutorRegistry
    from agentrelay_worker.worker import Worker

    worker = Worker(client, config, ExecutorRegistry())
    thread = threading.Thread(target=worker.run_forever)
    thread.start()
    try:
        assert first_claim.wait(1)
        started = time.monotonic()
        worker.wake()
        assert second_claim.wait(1)
        assert time.monotonic() - started < 1
    finally:
        worker.request_stop()
        thread.join(1)
    assert not thread.is_alive()


def test_periodic_polling_remains_without_rabbit_messages(worker_config) -> None:
    config = replace(worker_config, poll_interval=0.02)
    client = Mock()
    client.claim.return_value = None
    from agentrelay_worker.executors.base import ExecutorRegistry
    from agentrelay_worker.worker import Worker

    worker = Worker(client, config, ExecutorRegistry())
    thread = threading.Thread(target=worker.run_forever)
    thread.start()
    try:
        deadline = time.monotonic() + 1
        while client.claim.call_count < 2 and time.monotonic() < deadline:
            time.sleep(0.005)
        assert client.claim.call_count >= 2
    finally:
        worker.request_stop()
        thread.join(1)


def test_connection_failure_retries_with_backoff_without_logging_password(
    monkeypatch, caplog
) -> None:
    fake_pika = Mock()
    fake_pika.URLParameters.side_effect=lambda _url: object()
    connection = Mock()
    connection.is_open = True
    channel = connection.channel.return_value
    channel.is_open = True
    fake_pika.BlockingConnection.side_effect = [
        RuntimeError("amqp://user:super-secret@rabbit:5672/"),
        connection,
    ]
    monkeypatch.setattr("agentrelay_worker.rabbit._load_pika", lambda: fake_pika)
    listener = RabbitWakeListener(
        "amqp://user:super-secret@rabbit:5672/",
        "agentrelay.node.ready",
        Mock(),
        reconnect_initial=0.01,
        reconnect_max=0.01,
        stop_timeout=1,
    )
    channel.start_consuming.side_effect = listener._stop.set

    listener.start()
    assert listener._thread is not None
    listener._thread.join(1)
    listener.stop()

    assert not listener.is_running
    assert fake_pika.BlockingConnection.call_count == 2
    channel.queue_declare.assert_called_once_with(
        queue="agentrelay.node.ready", durable=True
    )
    channel.basic_consume.assert_called_once()
    assert "super-secret" not in caplog.text
    assert "amqp://user" not in caplog.text


def test_missing_rabbit_extra_is_explicit(monkeypatch) -> None:
    monkeypatch.setattr(
        "agentrelay_worker.rabbit._load_pika",
        lambda: (_ for _ in ()).throw(ConfigurationError("install .[rabbit]")),
    )
    listener = RabbitWakeListener("amqp://unused", "agentrelay.node.ready", Mock())
    with pytest.raises(ConfigurationError, match="rabbit"):
        listener.start()


def test_main_starts_and_stops_configured_listener(monkeypatch, worker_config) -> None:
    module = importlib.import_module("agentrelay_worker.main")
    config = replace(worker_config, rabbitmq_url="amqp://user:password@rabbit")
    registry = Mock()
    listener = Mock()
    worker = Mock()
    client_context = MagicMock()
    monkeypatch.setattr(module, "configure_logging", Mock())
    monkeypatch.setattr(module, "configure_telemetry", Mock())
    monkeypatch.setattr(module.WorkerConfig, "from_env", classmethod(lambda _cls: config))
    monkeypatch.setattr(module, "build_executor_registry", Mock(return_value=registry))
    monkeypatch.setattr(module, "ControlPlaneClient", Mock(return_value=client_context))
    monkeypatch.setattr(module, "Worker", Mock(return_value=worker))
    build_listener = Mock(return_value=listener)
    monkeypatch.setattr(module, "build_rabbit_listener", build_listener)
    monkeypatch.setattr(module.signal, "signal", Mock())

    assert module.main() == 0

    build_listener.assert_called_once_with(config, worker.wake)
    listener.start.assert_called_once_with()
    worker.run_forever.assert_called_once_with()
    listener.stop.assert_called_once_with()
    registry.close.assert_called_once_with()
