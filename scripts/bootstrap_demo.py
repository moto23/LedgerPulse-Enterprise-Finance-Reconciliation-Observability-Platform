#!/usr/bin/env python3
"""Generate, import, and reconcile the synthetic demo dataset."""

from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path


def main() -> None:
    args = parse_args()
    root = Path(__file__).resolve().parents[1]
    generator = root / "scripts" / "generate_sample_data.py"
    importer = root / "scripts" / "import_sample_data.py"
    output = Path(args.output)

    subprocess.run(
        [
            sys.executable,
            str(generator),
            "--output",
            str(output),
            "--orders",
            str(args.orders),
            "--payments",
            str(args.payments),
            "--seed",
            str(args.seed),
        ],
        cwd=root,
        check=True,
    )
    subprocess.run(
        [
            sys.executable,
            str(importer),
            "--base-url",
            args.base_url,
            "--data-dir",
            str(output),
            "--run",
        ],
        cwd=root,
        check=True,
    )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Generate and import the demo reconciliation dataset.")
    parser.add_argument("--base-url", default="http://localhost:8080", help="Backend API base URL.")
    parser.add_argument("--output", default="sample-data", help="CSV output directory.")
    parser.add_argument("--orders", type=int, default=50_000, help="Number of orders to generate.")
    parser.add_argument("--payments", type=int, default=48_000, help="Minimum number of payment records.")
    parser.add_argument("--seed", type=int, default=20260607, help="Deterministic random seed.")
    return parser.parse_args()


if __name__ == "__main__":
    main()
