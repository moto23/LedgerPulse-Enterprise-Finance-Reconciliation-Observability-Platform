#!/usr/bin/env python3
"""Measure import and reconciliation timings against a running local API."""

from __future__ import annotations

import argparse
import csv
import json
import math
import sys
import time
import uuid
from pathlib import Path
from urllib import request
from urllib.error import URLError

from api_session import authenticated_opener


FILES = [
    ("orders", "orders.csv"),
    ("payments", "payments.csv"),
    ("refunds", "refunds.csv"),
    ("provider-settlements", "provider_settlements.csv"),
]
SMALL_FIXTURE = Path(__file__).resolve().parents[1] / "sample-data" / "demo-small"
SMALL_BREAKDOWN = {
    "MATCHED": 1,
    "UNMATCHED_ORDER": 1,
    "ORPHAN_PAYMENT": 1,
    "AMOUNT_MISMATCH": 1,
    "DUPLICATE_PAYMENT": 1,
    "REFUND_MISMATCH": 1,
    "SETTLEMENT_DELAYED": 0,
}


def post_multipart(opener, url: str, path: Path, source_batch_id: str) -> dict:
    boundary = f"----billing-demo-{uuid.uuid4().hex}"
    body = bytearray()
    body.extend(part(boundary, "sourceBatchId", source_batch_id))
    body.extend(f"--{boundary}\r\n".encode())
    body.extend(f'Content-Disposition: form-data; name="file"; filename="{path.name}"\r\n'.encode())
    body.extend(b"Content-Type: text/csv\r\n\r\n")
    body.extend(path.read_bytes())
    body.extend(f"\r\n--{boundary}--\r\n".encode())

    req = request.Request(url, data=bytes(body), method="POST")
    req.add_header("Content-Type", f"multipart/form-data; boundary={boundary}")
    req.add_header("Content-Length", str(len(body)))
    with opener.open(req, timeout=300) as response:
        return json.loads(response.read().decode("utf-8"))


def post_json(opener, url: str, timeout: float) -> dict:
    req = request.Request(url, data=b"{}", headers={"Content-Type": "application/json"}, method="POST")
    with opener.open(req, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def get_json(opener, url: str, timeout: float = 60) -> dict:
    with opener.open(url, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def part(boundary: str, name: str, value: str) -> bytes:
    return (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="{name}"\r\n\r\n'
        f"{value}\r\n"
    ).encode()


def timed(func) -> tuple[dict, float]:
    start = time.perf_counter()
    result = func()
    return result, round((time.perf_counter() - start) * 1000, 2)


def wait_for_run(opener, url: str, run: dict, deadline: float, interval: float) -> tuple[dict, str]:
    run_id = run["id"]
    while time.monotonic() < deadline:
        status = run["status"]
        if status in ("COMPLETED", "FAILED", "CANCELLED"):
            return run, status
        if status != "STARTED":
            raise ValueError(f"Run {run_id} returned unknown status {status!r}")
        time.sleep(min(interval, max(0, deadline - time.monotonic())))
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        try:
            current = get_json(opener, f"{url}/{run_id}", timeout=remaining)
        except (TimeoutError, URLError) as exc:
            if isinstance(exc, TimeoutError) or isinstance(getattr(exc, "reason", None), TimeoutError):
                break
            raise
        if current["id"] != run_id:
            raise ValueError(f"Expected run {run_id}, received {current['id']}")
        run = current
    return run, "TIMEOUT"


def verify_results(run: dict, summary: dict, inputs: dict, check_small_fixture: bool) -> None:
    breakdown = summary["statusBreakdown"]
    matched = breakdown["MATCHED"]
    total = sum(breakdown.values())
    if (run["finishedAt"] is None or run["durationMs"] is None or run["progressPercent"] != 100
            or summary["runId"] != run["id"]
            or (matched, total - matched, total)
            != (run["matchedCount"], run["exceptionCount"], run["resultCount"])):
        raise ValueError(f"Run {run['id']} disagrees with the persisted result breakdown")
    if inputs and (run["totalOrders"], run["totalPayments"]) != (inputs["orders"], inputs["payments"]):
        raise ValueError(f"Run {run['id']} input counts differ from the imported CSVs")
    if check_small_fixture and breakdown != SMALL_BREAKDOWN:
        raise ValueError(f"Run {run['id']} disagrees with the demo-small expected results")


def main() -> int:
    args = parse_args()
    opener = authenticated_opener(args.base_url)
    data_dir = Path(args.data_dir)
    run_id = uuid.uuid4().hex[:10]
    measurements = {
        "baseUrl": args.base_url,
        "dataDir": str(data_dir),
        "imports": [],
    }

    health, health_ms = timed(lambda: get_json(opener, f"{args.base_url}/actuator/health"))
    measurements["health"] = health.get("status")
    measurements["healthMs"] = health_ms

    inputs = {}
    if not args.skip_import:
        for import_type, filename in FILES:
            path = data_dir / filename
            if not path.exists():
                raise SystemExit(f"Missing {path}. Run generate_sample_data.py first.")
            with path.open(encoding="utf-8", newline="") as csv_file:
                reader = csv.reader(csv_file)
                next(reader, None)
                inputs[import_type] = sum(1 for row in reader if row)
            result, elapsed_ms = timed(
                lambda import_type=import_type, path=path: post_multipart(
                    opener,
                    f"{args.base_url}/api/imports/{import_type}",
                    path,
                    f"benchmark-{run_id}-{import_type}",
                ),
            )
            if (result["status"] != "COMPLETED" or result["errorCount"] != 0
                    or result["rowsProcessed"] != inputs[import_type]):
                raise ValueError(f"{import_type} import did not load all {inputs[import_type]} rows: {result}")
            measurements["imports"].append(
                {
                    "type": import_type,
                    "rowsProcessed": result["rowsProcessed"],
                    "errorCount": result["errorCount"],
                    "status": result["status"],
                    "clientMs": elapsed_ms,
                    "serverMs": result["durationMs"],
                }
            )

    url = f"{args.base_url}/api/reconciliation-runs"
    started = time.monotonic()
    try:
        accepted, acceptance_ms = timed(lambda: post_json(opener, url, args.timeout))
    except (TimeoutError, URLError) as exc:
        if not (isinstance(exc, TimeoutError) or isinstance(getattr(exc, "reason", None), TimeoutError)):
            raise
        measurements["reconciliation"] = {"outcome": "TIMEOUT", "stage": "submission"}
        print(json.dumps(measurements, indent=2, sort_keys=True))
        return 1

    reconciliation, outcome = wait_for_run(opener, url, accepted, started + args.timeout, args.poll_interval)
    measurements["reconciliation"] = {
        "runId": reconciliation["id"],
        "status": reconciliation["status"],
        "totalOrders": reconciliation["totalOrders"],
        "totalPayments": reconciliation["totalPayments"],
        "matchedCount": reconciliation["matchedCount"],
        "exceptionCount": reconciliation["exceptionCount"],
        "resultCount": reconciliation["resultCount"],
        "outcome": outcome,
        "errorMessage": reconciliation["errorMessage"],
        "acceptanceMs": acceptance_ms,
        "clientMs": round((time.monotonic() - started) * 1000, 2),
        "serverMs": reconciliation["durationMs"],
    }
    if outcome == "COMPLETED":
        summary = get_json(opener, f"{args.base_url}/api/dashboard/summary?runId={reconciliation['id']}")
        verify_results(reconciliation, summary, inputs, bool(inputs) and data_dir.resolve() == SMALL_FIXTURE)
        measurements["reconciliation"]["statusBreakdown"] = summary["statusBreakdown"]
        if args.expect_breakdown:
            expected = json.loads(Path(args.expect_breakdown).read_text(encoding="utf-8"))
            if summary["statusBreakdown"] != expected:
                raise ValueError(f"Run {reconciliation['id']} disagrees with expected counts: "
                                 f"{summary['statusBreakdown']} (expected {expected})")
            measurements["reconciliation"]["expectedBreakdownVerified"] = True
        if reconciliation["durationMs"] > 0:
            measurements["reconciliation"]["resultsPerSecond"] = round(
                reconciliation["resultCount"] * 1000 / reconciliation["durationMs"], 2)
    if measurements["imports"]:
        rows = sum(item["rowsProcessed"] for item in measurements["imports"])
        duration = sum(item["clientMs"] for item in measurements["imports"])
        measurements["importTotals"] = {
            "rows": rows, "clientMs": round(duration, 2),
            "serverMs": sum(item["serverMs"] for item in measurements["imports"]),
            "rowsPerSecond": round(rows * 1000 / duration, 2) if duration else None,
        }
    print(json.dumps(measurements, indent=2, sort_keys=True))
    return 0 if outcome == "COMPLETED" else 1


def positive_seconds(value: str) -> float:
    seconds = float(value)
    if not math.isfinite(seconds) or seconds <= 0:
        raise argparse.ArgumentTypeError("seconds must be finite and greater than zero")
    return seconds


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Benchmark import and reconciliation API timings.")
    parser.add_argument("--base-url", default="http://localhost:8080", help="Backend API base URL.")
    parser.add_argument("--data-dir", default="sample-data", help="Directory containing generated CSV files.")
    parser.add_argument("--skip-import", action="store_true", help="Only benchmark a reconciliation run.")
    parser.add_argument("--expect-breakdown", help="Verify every persisted status count against a fixture manifest.")
    parser.add_argument("--timeout", type=positive_seconds, default=120,
                        help="Reconciliation submission and polling deadline in seconds (default: 120).")
    parser.add_argument("--poll-interval", type=positive_seconds, default=0.25,
                        help="Seconds between run status checks (default: 0.25).")
    return parser.parse_args()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, KeyError) as exc:
        sys.exit(f"Benchmark failed: {exc}")
