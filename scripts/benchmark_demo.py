#!/usr/bin/env python3
"""Measure import and reconciliation timings against a running local API."""

from __future__ import annotations

import argparse
import json
import time
import uuid
from pathlib import Path
from urllib import request


FILES = [
    ("orders", "orders.csv"),
    ("payments", "payments.csv"),
    ("refunds", "refunds.csv"),
    ("provider-settlements", "provider_settlements.csv"),
]


def post_multipart(url: str, path: Path, source_batch_id: str) -> dict:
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
    with request.urlopen(req, timeout=300) as response:
        return json.loads(response.read().decode("utf-8"))


def post_json(url: str) -> dict:
    req = request.Request(url, data=b"", method="POST")
    with request.urlopen(req, timeout=300) as response:
        return json.loads(response.read().decode("utf-8"))


def get_json(url: str) -> dict:
    with request.urlopen(url, timeout=60) as response:
        return json.loads(response.read().decode("utf-8"))


def part(boundary: str, name: str, value: str) -> bytes:
    return (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="{name}"\r\n\r\n'
        f"{value}\r\n"
    ).encode()


def timed(label: str, func) -> tuple[dict, float]:
    start = time.perf_counter()
    result = func()
    return result, round((time.perf_counter() - start) * 1000, 2)


def main() -> None:
    args = parse_args()
    data_dir = Path(args.data_dir)
    run_id = uuid.uuid4().hex[:10]
    measurements: dict[str, object] = {
        "baseUrl": args.base_url,
        "dataDir": str(data_dir),
        "imports": [],
    }

    health, health_ms = timed("health", lambda: get_json(f"{args.base_url}/actuator/health"))
    measurements["health"] = health.get("status")
    measurements["healthMs"] = health_ms

    if not args.skip_import:
        for import_type, filename in FILES:
            path = data_dir / filename
            if not path.exists():
                raise SystemExit(f"Missing {path}. Run generate_sample_data.py first.")
            result, elapsed_ms = timed(
                f"import:{import_type}",
                lambda import_type=import_type, path=path: post_multipart(
                    f"{args.base_url}/api/imports/{import_type}",
                    path,
                    f"benchmark-{run_id}-{import_type}",
                ),
            )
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

    reconciliation, reconciliation_ms = timed(
        "reconciliation",
        lambda: post_json(f"{args.base_url}/api/reconciliation-runs"),
    )
    measurements["reconciliation"] = {
        "runId": reconciliation["id"],
        "status": reconciliation["status"],
        "totalOrders": reconciliation["totalOrders"],
        "totalPayments": reconciliation["totalPayments"],
        "matchedCount": reconciliation["matchedCount"],
        "exceptionCount": reconciliation["exceptionCount"],
        "resultCount": reconciliation["resultCount"],
        "clientMs": reconciliation_ms,
        "serverMs": reconciliation["durationMs"],
    }
    print(json.dumps(measurements, indent=2, sort_keys=True))


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Benchmark import and reconciliation API timings.")
    parser.add_argument("--base-url", default="http://localhost:8080", help="Backend API base URL.")
    parser.add_argument("--data-dir", default="sample-data", help="Directory containing generated CSV files.")
    parser.add_argument("--skip-import", action="store_true", help="Only benchmark a reconciliation run.")
    return parser.parse_args()


if __name__ == "__main__":
    main()
