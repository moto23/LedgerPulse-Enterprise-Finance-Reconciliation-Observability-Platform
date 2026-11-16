# Import Staging and Idempotency

## Problem

Billing CSV imports are often retried after network failures, operator mistakes, or upstream re-delivery. A reliable import path must avoid partial ledger replacement and must make repeated delivery safe.

## Current Implementation

- Every import creates an `import_jobs` record with status, row counters, duration, `file_hash`, `source_batch_id`, and `idempotency_key`.
- If `sourceBatchId` is supplied, it becomes the idempotency key. Otherwise the service uses the SHA-256 file hash.
- A previously completed import with the same type and idempotency key is returned without reprocessing.
- Row-level validation errors are stored in `import_errors`.
- Ledger tables are replaced only when the full file validates with zero row-level errors.
- CSV files are processed with a two-pass streaming boundary: the first pass validates rows and stores errors, and the second pass replaces the ledger and persists valid rows in batches.
- The importer does not need to keep the full ledger in memory while preserving the "failed validation does not replace active data" guarantee.

## Staging Table Design

`import_staging_batches` is included as the explicit production design direction. A production-scale importer would use it as the batch control plane:

1. Create a staging batch with `STARTED`.
2. Stream CSV data to staging tables, preferably with PostgreSQL `COPY`.
3. Validate required headers, types, uniqueness, and cross-file references.
4. Store row-level validation errors with job and row number.
5. In one transaction, replace the target ledger from validated staging rows.
6. Mark the batch `COMPLETED`, or mark it `FAILED` with the failure reason.

The portfolio implementation keeps the runtime path compact while still showing the important boundary: validation is separated from promotion, and promotion happens only after the file is known to be clean.

## Why It Matters

This shows retry-safe operational design: operators can re-upload a delivered file without duplicating rows, and failed validation does not corrupt the active ledger.
