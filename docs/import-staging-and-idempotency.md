# Import Staging and Idempotency

## Problem

Billing CSV imports are often retried after network failures, operator mistakes, or upstream re-delivery. A reliable import path must avoid partial ledger replacement and must make repeated delivery safe.

## Current Implementation

- Each new attempt commits a `STARTED` job before processing. It records row counters, duration, `file_hash`, `source_batch_id`, and `idempotency_key`.
- If `sourceBatchId` is supplied, it becomes the idempotency key. Otherwise the service uses the SHA-256 file hash.
- A previously completed import with the same type and idempotency key is returned without reprocessing.
- Row-level validation errors are stored in `import_errors`.
- Ledger tables are replaced only when the full file validates with zero row-level errors.
- After validation, the importer locks the permanent `ledger-promotion` row with `SELECT FOR UPDATE`. Deletion, the second CSV pass, batch writes, job completion and the success audit share one transaction. A batch flush sends SQL to the database. Commit publishes the entire replacement and releases the lock.
- A database or I/O failure rolls the replacement back. A separate transaction records the failed job and audit event. Each failed job keeps its key and its own attempt ID so repeated failures can be recorded and corrected. A completed delivery still claims its key for deduplication.
- Atomicity applies to one uploaded ledger. Reconciliation can span multiple separately committed uploads. Drain old importer instances before applying V6 because older versions delete the promotion lock row on release.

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
