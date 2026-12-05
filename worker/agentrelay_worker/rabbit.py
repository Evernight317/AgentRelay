"""Optional RabbitMQ wake-up listener; messages are hints, never work items."""

from __future__ import annotations

import logging
import threading
from typing import TYPE_CHECKING, Any, Callable

from .errors import ConfigurationError
from .logging_utils import log_event

if TYPE_CHECKING:
    from .config import WorkerConfig

logger = logging.getLogger(__name__)
DEFAULT_QUEUE = "agentrelay.node.ready"


class RabbitWakeListener:
    """Consume node.ready messages in one reconnecting background thread."""

    def __init__(
        self,
        url: str,
        queue: str,
        wake: Callable[[], None],
        *,
        reconnect_initial: float = 0.5,
        reconnect_max: float = 5.0,
        stop_timeout: float = 5.0,
    ) -> None:
        self._url = url
        self._queue = queue
        self._wake = wake
        self._reconnect_initial = reconnect_initial
        self._reconnect_max = reconnect_max
        self._stop_timeout = stop_timeout
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._pika: Any = None
        self._connection: Any = None
        self._channel: Any = None
        self._connection_lock = threading.Lock()

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._pika = _load_pika()
        self._stop.clear()
        self._thread = threading.Thread(
            target=self._run,
            name="rabbit-node-ready-listener",
            daemon=True,
        )
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        with self._connection_lock:
            connection = self._connection
        if connection is not None:
            try:
                # Pika BlockingConnection methods, other than this callback
                # scheduler, must only be used from the consumer thread.
                connection.add_callback_threadsafe(self._stop_consuming)
            except Exception:
                # The listener thread owns final close and may already have won
                # the race with a broker disconnect.
                pass
        thread = self._thread
        if thread is not None and thread is not threading.current_thread():
            thread.join(self._stop_timeout)
            if thread.is_alive():
                log_event(logger, logging.WARNING, "rabbit_listener_stop_timeout")

    def close(self) -> None:
        self.stop()

    @property
    def is_running(self) -> bool:
        return self._thread is not None and self._thread.is_alive()

    def _on_message(
        self,
        channel: Any,
        method: Any,
        _properties: Any,
        _body: bytes,
    ) -> None:
        # Do not deserialize or execute the payload. An acknowledged wake hint
        # can be lost before wake(); periodic polling remains the fallback.
        channel.basic_ack(delivery_tag=method.delivery_tag)
        self._wake()

    def _run(self) -> None:
        backoff = self._reconnect_initial
        while not self._stop.is_set():
            try:
                self._consume_once()
                if not self._stop.is_set():
                    log_event(logger, logging.WARNING, "rabbit_connection_closed")
            except Exception as exc:
                if not self._stop.is_set():
                    # Exception text can contain URLParameters with credentials.
                    # Log only its type; never log the configured AMQP URL.
                    log_event(
                        logger,
                        logging.WARNING,
                        "rabbit_connection_failed",
                        errorType=type(exc).__name__,
                    )
            if self._stop.is_set():
                break
            log_event(
                logger,
                logging.INFO,
                "rabbit_reconnect_scheduled",
                retrySeconds=backoff,
            )
            if self._stop.wait(backoff):
                break
            backoff = min(backoff * 2, self._reconnect_max)

    def _consume_once(self) -> None:
        parameters = self._pika.URLParameters(self._url)
        connection = self._pika.BlockingConnection(parameters)
        with self._connection_lock:
            self._connection = connection
        try:
            channel = connection.channel()
            with self._connection_lock:
                self._channel = channel
            # Matches the durable queue declared by the control plane. The
            # control plane remains responsible for exchange/routing binding.
            channel.queue_declare(queue=self._queue, durable=True)
            channel.basic_qos(prefetch_count=1)
            channel.basic_consume(
                queue=self._queue,
                on_message_callback=self._on_message,
                auto_ack=False,
            )
            log_event(logger, logging.INFO, "rabbit_listener_ready", queue=self._queue)
            if self._stop.is_set():
                channel.stop_consuming()
            else:
                channel.start_consuming()
        finally:
            with self._connection_lock:
                self._channel = None
                self._connection = None
            if connection.is_open:
                connection.close()

    def _stop_consuming(self) -> None:
        with self._connection_lock:
            channel = self._channel
        if channel is not None and channel.is_open:
            channel.stop_consuming()


def build_rabbit_listener(
    config: WorkerConfig, wake: Callable[[], None]
) -> RabbitWakeListener | None:
    """Return None without importing pika when RABBITMQ_URL is absent."""

    if config.rabbitmq_url is None:
        return None
    return RabbitWakeListener(config.rabbitmq_url, config.rabbitmq_queue, wake)


def _load_pika() -> Any:
    try:
        import pika
    except ImportError as exc:
        raise ConfigurationError(
            "RABBITMQ_URL is set; install the worker with .[rabbit]"
        ) from exc
    return pika
