# ADR 0002: Validate CSV Imports Before Replacing Ledger Tables

## Status

Accepted

## Context

CSV provider files can contain malformed dates, invalid amounts, missing required fields, or unexpected blank values. Replacing a ledger table with partially valid data can create misleading reconciliation results.

## Decision

CSV imports parse every row, collect row-level validation errors, and persist those errors in `import_errors`. The target ledger table is replaced only when the file has zero validation errors.

## Consequences

- Bad files do not pollute ledger tables.
- Operators can inspect the first 100 row-level errors from `GET /api/imports/{jobId}/errors`.
- Large-file parsing still uses in-memory validated rows in this demo. A production version could stage valid rows in a temporary table and swap atomically after validation.
