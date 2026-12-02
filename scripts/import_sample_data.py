#!/usr/bin/env python3
"""Import generated sample CSV files into the local API."""

from __future__ import annotations

import argparse
import json
import uuid
from pathlib import Path
from urllib import request

from api_session import authenticated_opener


FILES = [
    ("orders", "orders.csv"),
    ("payments", "payments.csv"),
    ("refunds", "refunds.csv"),
    ("provider-settlements", "provider_settlements.csv"),
]


def post_multipart(opener, url: str, path: Path) -> dict:
    boundary = f"----billing-demo-{uuid.uuid4().hex}"
    body = bytearray()
    body.extend(f"--{boundary}\r\n".encode())
    body.extend(f'Content-Disposition: form-data; name="file"; filename="{path.name}"\r\n'.encode())
    body.extend(b"Content-Type: text/csv\r\n\r\n")
    body.extend(path.read_bytes())
    body.extend(f"\r\n--{boundary}--\r\n".encode())

    req = request.Request(url, data=bytes(body), method="POST")
    req.add_header("Content-Type", f"multipart/form-data; boundary={boundary}")
    req.add_header("Content-Length", str(len(body)))
    with opener.open(req, timeout=120) as response:
        return json.loads(response.read().decode("utf-8"))


def post_json(opener, url: str) -> dict:
    req = request.Request(url, data=b"{}", headers={"Content-Type": "application/json"}, method="POST")
    with opener.open(req, timeout=120) as response:
        return json.loads(response.read().decode("utf-8"))


def main() -> None:
    args = parse_args()
    opener = authenticated_opener(args.base_url)
    data_dir = Path(args.data_dir)
    for import_type, filename in FILES:
        path = data_dir / filename
        if not path.exists():
            raise SystemExit(f"Missing {path}. Run generate_sample_data.py first.")
        result = post_multipart(opener, f"{args.base_url}/api/imports/{import_type}", path)
        print(f"{result['importType']}: {result['rowsProcessed']:,} rows")

    if args.run:
        run = post_json(opener, f"{args.base_url}/api/reconciliation-runs")
        print(f"Run #{run['id']} accepted ({run['status']})")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Import generated sample data into the API.")
    parser.add_argument("--base-url", default="http://localhost:8080", help="Backend API base URL.")
    parser.add_argument("--data-dir", default="sample-data", help="Directory containing generated CSV files.")
    parser.add_argument("--run", action="store_true", help="Run reconciliation after imports.")
    return parser.parse_args()


if __name__ == "__main__":
    main()
