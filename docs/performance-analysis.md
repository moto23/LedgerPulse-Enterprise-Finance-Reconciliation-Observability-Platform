# Performance Analysis

## Baseline Dataset

The default synthetic dataset is intentionally larger than a toy demo:

- 50,000 orders
- At least 48,000 payment records
- Refunds, duplicate payments, amount mismatches, currency mismatches, delayed settlements, timezone cutoff cases, missing payments, and orphan payments

## Reconciliation Complexity

The engine indexes provider data before classifying orders:

- payments grouped by `order_id`
- refunds grouped by `order_id`
- settlements grouped by `payment_id`
- known order IDs and payment IDs stored in sets

That keeps the main matching path approximately linear in the size of the imported ledgers:

```text
O(orders + payments + refunds + settlements)
```

This is a better portfolio signal than nested order/payment scans, which would degrade toward `O(orders * payments)`.

## Database Considerations

The run model stores immutable result rows per reconciliation run. This favors auditability and repeatable investigation. For larger production workloads, the natural next steps are:

- partition `reconciliation_results` by run date or run ID range;
- add covering indexes for `(run_id, status)` and search fields;
- move large CSV ingestion to PostgreSQL `COPY` into staging tables;
- persist rule-level timings to identify hot rules;
- process independent run segments concurrently when rule semantics allow it.

## Streaming Exception Export

The public export endpoint uses Spring MVC `StreamingResponseBody` and pages through exception results. The backend writes CSV rows directly to the response stream while preserving spreadsheet formula escaping.

This keeps the export path bounded by page size instead of the full report size.

## Scoped Runs

Reconciliation runs can be scoped by business date, provider, currency, and cutoff timezone. They can also carry rule configuration such as settlement grace days and refund tolerance amount.

Those values are captured in the run record and included in `config_hash`, so a reviewer can distinguish "same data, different rule settings" from "same rule settings, different imported data."

## Import Memory Boundary

CSV import uses two streaming passes over the uploaded file. The first pass validates records and stores row-level errors. If the file is clean, the second pass replaces the active ledger and persists rows in batches.

This avoids retaining the full ledger as Java objects while preserving atomic promotion semantics.

## Benchmark Script

Use `scripts/benchmark_demo.py` against a running local stack:

```bash
python scripts/benchmark_demo.py --data-dir sample-data
python scripts/benchmark_demo.py --skip-import
```

The script reports client-side timings, server-side import durations, run counters, matched count, exception count, and result count as JSON.

## What To Discuss In A Review

The important engineering choices are not just raw speed. The system demonstrates deterministic rule priority, immutable run results, batch import safety, and metrics that make performance regressions visible.
