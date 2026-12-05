#!/usr/bin/env python3
"""Kill a real Worker during execution and measure a replacement's recovery.

Run only against a disposable local AgentRelay. The script starts and stops only
Python processes that it directly owns; it never selects unrelated processes.
"""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import tempfile
import time
import uuid
from contextlib import contextmanager
from pathlib import Path
from typing import Any

from e2e_demo import Api, TERMINAL, events, get_task, wait_for


def start_worker(python: str, worker_dir: Path, worker_id: str, url: str,
                 token: str, log_path: Path) -> tuple[subprocess.Popen, Any]:
    env = os.environ.copy()
    env.update({
        "CONTROL_PLANE_URL": url,
        "WORKER_TOKEN": token,
        "WORKER_ID": worker_id,
        "SUPPORTED_TYPES": "demo",
        "POLL_INTERVAL": "0.1",
        "LEASE_SECONDS": "2",
        "HEARTBEAT_INTERVAL": "0.5",
        "DEMO_STEP_DELAY": "0.2",
        "PYTHONUNBUFFERED": "1",
    })
    log = log_path.open("wb")
    process = subprocess.Popen(
        [python, "-m", "agentrelay_worker.main"], cwd=worker_dir,
        env=env, stdout=log, stderr=subprocess.STDOUT,
    )
    return process, log


def force_kill_owned(process: subprocess.Popen) -> None:
    """Kill the exact owned process tree, including Windows venv base-Python children."""
    if process.poll() is not None:
        return
    if os.name == "nt":
        # A Windows venv python.exe can launch the base interpreter as a child;
        # process.kill() alone would leave that child executing the claimed node.
        subprocess.run(
            ["taskkill", "/PID", str(process.pid), "/T", "/F"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False,
        )
    else:
        process.kill()
    process.wait(timeout=5)


def stop_owned(process: subprocess.Popen | None, log: Any = None) -> None:
    if process is not None and process.poll() is None:
        if os.name == "nt":
            force_kill_owned(process)
        else:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                force_kill_owned(process)
    if log is not None:
        log.close()


@contextmanager
def persistent_log_directory():
    # Retain evidence on both success and failure instead of deleting the only
    # Worker logs when an assertion fails. The OS temp cleaner can reclaim it.
    path = Path(tempfile.mkdtemp(prefix="agentrelay-fault-"))
    print(f"fault logs: {path}", flush=True)
    yield path


def create_task(api: Api, run: int) -> str:
    body = {
        "goal": f"Fault injection run {run}: recover after worker death",
        "nodes": [{
            "key": "main", "type": "demo",
            "payload": {"message": f"fault-{run}", "steps": 30},
            "dependsOn": [], "maxAttempts": 3,
        }],
    }
    result = api.call("POST", "/api/v1/tasks", body, f"fault-{run}-{uuid.uuid4().hex}")
    return result.get("id", result.get("taskId"))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--url", default=os.getenv("CONTROL_PLANE_URL", "http://localhost:8080"))
    parser.add_argument("--api-key", default=os.getenv("API_KEY", "dev-api-key"))
    parser.add_argument("--worker-token", default=os.getenv("WORKER_TOKEN", "dev-worker-token"))
    parser.add_argument("--python", default=sys.executable)
    parser.add_argument("--worker-dir", type=Path, default=Path(__file__).resolve().parents[1] / "worker")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--timeout", type=float, default=60)
    args = parser.parse_args()

    api = Api(args.url, args.api_key)
    reports: list[dict[str, Any]] = []
    with persistent_log_directory() as temp:
        for run in range(1, args.runs + 1):
            first = second = None
            first_log = second_log = None
            try:
                first, first_log = start_worker(
                    args.python, args.worker_dir, f"fault-a-{run}", args.url,
                    args.worker_token, Path(temp) / f"worker-a-{run}.log",
                )
                task_id = create_task(api, run)
                leased = wait_for(
                    api, task_id,
                    lambda t: t["nodes"] and t["nodes"][0]["status"] == "LEASED",
                    args.timeout,
                )
                time.sleep(0.8)  # allow at least one real execution/checkpoint interval
                if first.poll() is not None:
                    raise RuntimeError(f"first worker exited before injection; see {Path(temp) / f'worker-a-{run}.log'}")
                killed_at = time.monotonic()
                force_kill_owned(first)
                first_log.close()
                first_log = None

                second, second_log = start_worker(
                    args.python, args.worker_dir, f"fault-b-{run}", args.url,
                    args.worker_token, Path(temp) / f"worker-b-{run}.log",
                )
                final = wait_for(api, task_id, lambda t: t["status"] in TERMINAL, args.timeout)
                recovered_in = time.monotonic() - killed_at
                task_events = events(api, task_id)
                sequences = [int(e.get("eventSequence", e.get("sequence"))) for e in task_events]
                assert final["status"] == "SUCCEEDED", final
                assert final["nodes"][0]["attempts"] >= 2, final
                assert sequences == list(range(1, len(sequences) + 1)), sequences
                reports.append({
                    "run": run, "taskId": task_id, "status": final["status"],
                    "attempts": final["nodes"][0]["attempts"],
                    "killToSuccessSeconds": round(recovered_in, 3),
                    "eventCount": len(sequences),
                })
                print(json.dumps(reports[-1], ensure_ascii=False), flush=True)
            finally:
                stop_owned(first, first_log)
                stop_owned(second, second_log)

    summary = {
        "runs": len(reports),
        "allRecovered": all(r["status"] == "SUCCEEDED" for r in reports),
        "results": reports,
        "note": "Measures kill-to-success for deterministic demo tasks; not a production SLA.",
    }
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0 if summary["allRecovered"] else 1


if __name__ == "__main__":
    sys.exit(main())
