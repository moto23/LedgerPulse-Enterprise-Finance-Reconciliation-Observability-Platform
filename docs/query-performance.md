# Query Performance Notes

## Read Paths

The dashboard uses three primary read paths:

- latest run summary for metric cards and status breakdown;
- paginated exception queue filtered by run, reconciliation status, workflow status, and search term;
- streaming exception export using the same filters as the queue.

The queue and export are deliberately separated. The UI page reads a bounded page for fast interaction, while export uses `StreamingResponseBody` and pages through results so a large exception report does not need to be built as one in-memory string.

## Current Index Strategy

The schema includes indexes that support the dominant operational lookups:

- reconciliation results by `run_id`;
- reconciliation results by `status`;
- order/payment search fields;
- import jobs by creation time;
- workflow events by `result_id`;
- reconciliation run scope by business date and provider.

For the portfolio dataset size, these indexes keep the dashboard responsive without adding database-specific complexity that would hide the core reconciliation logic.

## Why Search Is Intentionally Simple

Search is scoped to order ID and payment ID. The demo avoids broad text search because billing operations usually investigate with exact ledger identifiers from provider files, tickets, or audit logs.

At larger scale, a production system would likely add:

- normalized searchable reference columns;
- provider-specific external reference indexes;
- keyset pagination for deep result queues;
- partitioning for `reconciliation_results` by run date or run ID range;
- PostgreSQL `COPY` into staging tables for very large imports.

## Streaming Export Boundary

CSV export applies formula escaping and regular CSV escaping per row while streaming. This protects spreadsheet users and avoids creating a large `String` for the whole report.

The compatibility service method that returns a `String` is kept for focused unit/contract tests, but the public REST endpoint uses streaming.
