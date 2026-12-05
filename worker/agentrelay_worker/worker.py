"""Polling worker with fencing-token validation and cooperative cancellation."""

from __future__ import annotations

import json
import logging
import threading
from typing import NoReturn

from .client import ControlPlaneClient
from .config import WorkerConfig
from .errors import (
    ApprovalRequested,
    ControlPlaneError,
    ControlPlaneTransportError,
    ExecutionCancelled,
    ExecutionError,
    LeaseConflictError,
)
from .executors.base import ExecutorRegistry
from .logging_utils import log_event
from .models import Claim
from .telemetry import set_worker_span_attributes, worker_span

logger = logging.getLogger(__name__)


class LeaseExecutionContext:
    """Serialize lease operations and wake executors immediately on a conflict."""

    def __init__(
        self,
        client: ControlPlaneClient,
        config: WorkerConfig,
        claim: Claim,
        worker_stop: threading.Event,
    ) -> None:
        self.client = client
        self.config = config
        self.claim = claim
        self.worker_stop = worker_stop
        self._wake = threading.Event()
        self._lease_lost = threading.Event()
        self._released = threading.Event()
        self._lease_lock = threading.Lock()
        self._heartbeats_paused = False

    def check_active(self) -> None:
        if self._lease_lost.is_set():
            raise LeaseConflictError("heartbeat or lease operation reported a conflict")
        if self.worker_stop.is_set():
            raise ExecutionCancelled("worker shutdown requested")

    def sleep(self, seconds: float) -> None:
        self.check_active()
        if seconds > 0:
            self._wake.wait(seconds)
        self.check_active()

    def checkpoint(self, checkpoint: str, awaiting_approval: bool = False) -> None:
        with self._lease_lock:
            self.check_active()
            if awaiting_approval:
                # A heartbeat must not race the operation that deliberately releases
                # the lease and transitions the node to WAITING_APPROVAL.
                self._heartbeats_paused = True
            try:
                self.client.checkpoint(
                    self.claim.node_id,
                    self.config.worker_id,
                    self.claim.fencing_token,
                    checkpoint,
                    awaiting_approval,
                )
            except LeaseConflictError:
                self.mark_lease_lost()
                raise
            except Exception:
                self._heartbeats_paused = False
                raise
            if awaiting_approval:
                self._released.set()

    def request_approval(self, checkpoint: str) -> NoReturn:
        self.checkpoint(checkpoint, awaiting_approval=True)
        raise ApprovalRequested("checkpoint saved; waiting for approval")

    def heartbeat(self) -> None:
        with self._lease_lock:
            if (
                self._heartbeats_paused
                or self._released.is_set()
                or self.worker_stop.is_set()
                or self._lease_lost.is_set()
            ):
                return
            try:
                self.client.heartbeat(
                    self.claim.node_id,
                    self.config.worker_id,
                    self.claim.fencing_token,
                    self.config.lease_seconds,
                )
            except LeaseConflictError:
                self.mark_lease_lost()
                raise

    def mark_lease_lost(self) -> None:
        self._lease_lost.set()
        self._wake.set()

    def cancel_for_shutdown(self) -> None:
        self._wake.set()


class Worker:
    def __init__(
        self,
        client: ControlPlaneClient,
        config: WorkerConfig,
        executors: ExecutorRegistry,
    ) -> None:
        self.client = client
        self.config = config
        self.executors = executors
        self._stop = threading.Event()
        self._poll_wakeup = threading.Event()
        self._active_lock = threading.Lock()
        self._active_context: LeaseExecutionContext | None = None

    def wake(self) -> None:
        """Coalesce RabbitMQ hints into an interruptible polling wake-up."""

        self._poll_wakeup.set()

    def request_stop(self) -> None:
        self._stop.set()
        self._poll_wakeup.set()
        with self._active_lock:
            context = self._active_context
        if context is not None:
            context.cancel_for_shutdown()

    def run_forever(self) -> None:
        log_event(
            logger,
            logging.INFO,
            "worker_started",
            workerId=self.config.worker_id,
            supportedTypes=list(self.config.supported_types),
        )
        while not self._stop.is_set():
            try:
                claimed = self.run_once()
            except ControlPlaneError as exc:
                log_event(logger, logging.ERROR, "claim_failed", error=str(exc))
                claimed = False
            if not claimed:
                # Periodic polling remains authoritative. RabbitMQ only sets this
                # event, so duplicates coalesce into harmless extra empty claims.
                self._poll_wakeup.wait(self.config.poll_interval)
                self._poll_wakeup.clear()
        log_event(logger, logging.INFO, "worker_stopped", workerId=self.config.worker_id)

    def run_once(self) -> bool:
        """Claim and execute at most one node inside an optional trace span."""
        with worker_span("agentrelay.node.run_once"):
            return self._run_once()

    def _run_once(self) -> bool:
        claim = self.client.claim(
            self.config.worker_id,
            self.config.supported_types,
            self.config.lease_seconds,
        )
        if claim is None:
            return False

        fields = _claim_fields(self.config, claim)
        set_worker_span_attributes({
            "agentrelay.task_id": claim.task_id,
            "agentrelay.node_id": claim.node_id,
            "agentrelay.node_key": claim.node_key,
            "agentrelay.node_type": claim.node_type,
            "agentrelay.worker_id": self.config.worker_id,
            "agentrelay.fencing_token": claim.fencing_token,
            "agentrelay.attempt": claim.attempt,
        })
        log_event(logger, logging.INFO, "node_claimed", **fields)
        context = LeaseExecutionContext(self.client, self.config, claim, self._stop)
        with self._active_lock:
            self._active_context = context
        heartbeat_stop = threading.Event()
        heartbeat_thread = threading.Thread(
            target=self._heartbeat_loop,
            args=(context, heartbeat_stop),
            name=f"lease-heartbeat-{claim.node_id}",
            daemon=True,
        )
        heartbeat_thread.start()

        def stop_heartbeat() -> None:
            heartbeat_stop.set()
            if threading.current_thread() is not heartbeat_thread:
                heartbeat_thread.join()

        try:
            executor = self.executors.get(claim.node_type)
            result = executor.execute(claim, context)
            context.check_active()
            try:
                json.loads(result)
            except (TypeError, json.JSONDecodeError) as exc:
                raise ExecutionError("executor result must be a JSON string") from exc
            stop_heartbeat()
            # Close the race with a final heartbeat response: a lease lost while
            # stopping the thread must prevent any complete submission.
            context.check_active()
            self.client.complete(
                claim.node_id,
                self.config.worker_id,
                claim.fencing_token,
                result,
            )
            log_event(logger, logging.INFO, "node_completed", **fields)
        except ApprovalRequested:
            log_event(logger, logging.INFO, "approval_requested", **fields)
        except LeaseConflictError as exc:
            context.mark_lease_lost()
            log_event(logger, logging.WARNING, "lease_conflict_stopped", error=str(exc), **fields)
        except ExecutionCancelled:
            log_event(logger, logging.INFO, "execution_cancelled", **fields)
        except ControlPlaneError as exc:
            # A failed complete has an unknown outcome. Never follow it with fail;
            # control-plane recovery will resolve the lease without double submission.
            log_event(logger, logging.ERROR, "control_plane_operation_failed", error=str(exc), **fields)
        except ExecutionError as exc:
            self._submit_failure(claim, context, str(exc), exc.retryable, stop_heartbeat)
        except Exception as exc:  # SPI boundary: unexpected bugs become non-retryable failures.
            logger.exception("executor crashed")
            self._submit_failure(
                claim, context, f"{type(exc).__name__}: {exc}", False, stop_heartbeat
            )
        finally:
            stop_heartbeat()
            with self._active_lock:
                if self._active_context is context:
                    self._active_context = None
        return True

    def _submit_failure(
        self,
        claim: Claim,
        context: LeaseExecutionContext,
        error: str,
        retryable: bool,
        stop_heartbeat: object,
    ) -> None:
        # Stop heartbeat first, then close the race where its final response was 409.
        assert callable(stop_heartbeat)
        stop_heartbeat()
        try:
            context.check_active()
        except (LeaseConflictError, ExecutionCancelled) as exc:
            log_event(
                logger,
                logging.WARNING,
                "failure_submission_skipped",
                error=str(exc),
                **_claim_fields(self.config, claim),
            )
            return
        try:
            self.client.fail(
                claim.node_id,
                self.config.worker_id,
                claim.fencing_token,
                error,
                retryable,
            )
            log_event(
                logger,
                logging.INFO,
                "node_failed",
                retryable=retryable,
                **_claim_fields(self.config, claim),
            )
        except ControlPlaneError as submit_error:
            log_event(
                logger,
                logging.WARNING,
                "failure_submission_rejected",
                error=str(submit_error),
                **_claim_fields(self.config, claim),
            )

    def _heartbeat_loop(
        self, context: LeaseExecutionContext, stop: threading.Event
    ) -> None:
        while not stop.wait(self.config.heartbeat_interval):
            if self._stop.is_set():
                return
            try:
                context.heartbeat()
            except LeaseConflictError as exc:
                log_event(
                    logger,
                    logging.WARNING,
                    "heartbeat_lease_conflict",
                    error=str(exc),
                    **_claim_fields(self.config, context.claim),
                )
                return
            except ControlPlaneTransportError as exc:
                log_event(logger, logging.WARNING, "heartbeat_transport_error", error=str(exc))
            except ControlPlaneError as exc:
                log_event(logger, logging.WARNING, "heartbeat_rejected", error=str(exc))


def _claim_fields(config: WorkerConfig, claim: Claim) -> dict[str, object]:
    return {
        "workerId": config.worker_id,
        "taskId": claim.task_id,
        "nodeId": claim.node_id,
        "nodeKey": claim.node_key,
        "nodeType": claim.node_type,
        "fencingToken": claim.fencing_token,
        "attempt": claim.attempt,
    }
