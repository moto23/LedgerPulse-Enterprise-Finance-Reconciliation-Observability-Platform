#!/usr/bin/env python3
"""Measure interruption recovery with two already-ready workers on disposable PostgreSQL."""

import argparse
import json
import os
from pathlib import Path
from queue import Queue
import subprocess
from threading import Thread
import time

from benchmark_demo import get_json, post_json, wait_for_run
from api_session import authenticated_opener


def measure(args):
    workers = {
        "ledgerpulse-recovery-primary": ("http://127.0.0.1:5189", args.primary_pid),
        "ledgerpulse-recovery-standby": ("http://127.0.0.1:5190", args.standby_pid),
    }
    if len({pid for _, pid in workers.values()}) != 2 or min(pid for _, pid in workers.values()) <= 0:
        raise ValueError("Supply distinct process IDs for the disposable primary and standby.")
    sessions = {}
    listening = subprocess.check_output(["netstat", "-ano", "-p", "TCP"], text=True, timeout=10)
    owners = {cols[1]: int(cols[-1]) for line in listening.splitlines()
              if len(cols := line.split()) == 5 and cols[0] == "TCP" and cols[3] == "LISTENING"}
    for name, (url, _) in workers.items():
        if owners.get(url.removeprefix("http://")) != workers[name][1]:
            raise ValueError(f"The supplied PID does not own {url}")
        sessions[name] = authenticated_opener(url)
        if get_json(sessions[name], url + "/actuator/health", timeout=5)["status"] != "UP":
            raise ValueError(f"{name} is not ready")

    gate_source = Path(__file__).with_name("RecoveryGate.java")
    with subprocess.Popen(["java", "-cp", args.jdbc_driver, str(gate_source)],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as gate:
        lines = Queue()
        Thread(target=collect, args=(gate.stdout, lines), daemon=True).start()
        try:
            if lines.get(timeout=20) != "READY":
                raise ValueError("The database gate did not become ready")
            primary = next(iter(workers))
            first_url = workers[primary][0] + "/api/reconciliation-runs"
            accepted = post_json(sessions[primary], first_url, timeout=10)
            send(gate, str(accepted["id"]))
            label, _, owner = lines.get(timeout=30).partition(" ")
            if label != "BLOCKED" or owner not in workers:
                raise ValueError("The attempt was not observed at the controlled persistence point")
            survivor = next(name for name in workers if name != owner)
            endpoint = workers[survivor][0] + "/api/reconciliation-runs"
            started = time.perf_counter()
            kill = subprocess.run(["taskkill", "/F", "/PID", str(workers[owner][1])],
                                  capture_output=True, text=True, timeout=10)
            if kill.returncode:
                raise RuntimeError(f"Could not interrupt disposable worker: {kill.stderr.strip() or kill.stdout.strip()}")
            killed = time.perf_counter()
            send(gate, "UNLOCK")
            run, outcome = wait_for_run(sessions[survivor], endpoint, accepted, time.monotonic() + 12, 0.1)
            observed = time.perf_counter()
            if outcome != "FAILED" or run["resultCount"] != 0 or "interrupted" not in (run["errorMessage"] or ""):
                raise ValueError(f"Expected an interrupted failure with zero results, received {outcome}")
            send(gate, "VERIFY")
            tag, _, counts = lines.get(timeout=10).partition(" ")
            if tag != "VERIFIED":
                raise ValueError("Database verification failed")
            return {
                "runId": run["id"], "status": outcome, "reason": run["errorMessage"], "victim": owner,
                "alreadyReadySurvivor": survivor, "killIssuedToFailedMs": round((observed - started) * 1000, 2),
                "killCommandReturnedToFailedMs": round((observed - killed) * 1000, 2), "pollIntervalMs": 100,
                "visibleResults": 0, "failureAuditRows": 1, "ledgerHashUnchanged": True,
                "unchangedCounts": dict(zip(("orders", "payments", "refunds", "settlements", "cases",
                    "reversals", "priorResults"), map(int, counts.split(",")))),
            }
        finally:
            gate.stdin.close()
            try:
                gate.wait(timeout=3)
            except subprocess.TimeoutExpired:
                gate.terminate()


def send(process, command):
    process.stdin.write(command + "\n")
    process.stdin.flush()


def collect(stream, messages):
    for line in stream:
        messages.put(line.strip())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--primary-pid", type=int, required=True)
    parser.add_argument("--standby-pid", type=int, required=True)
    parser.add_argument("--jdbc-driver", required=True)
    parser.add_argument("--confirm-disposable", action="store_true", required=True,
                        help="Confirm that the two identified Windows JVMs and their database are disposable.")
    options = parser.parse_args()
    if os.name != "nt":
        parser.error("This harness uses Windows taskkill.")
    print(json.dumps(measure(options), indent=2))
