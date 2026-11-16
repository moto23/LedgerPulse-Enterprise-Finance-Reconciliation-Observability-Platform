# Backend Engineering Notes

## Import Safety

- Uploads are restricted to `.csv` files and a 50 MB multipart limit.
- CSV parsing validates required headers and required values.
- Invalid rows are persisted in `import_errors`.
- Ledger tables are replaced only after a file has zero row-level validation errors.
- Import jobs record status, row count, error count, duration, and audit events.
- Import jobs record SHA-256 file hash, optional source batch ID, and an idempotency key so safe retries can skip already completed files.
- CSV import uses a two-pass streaming validation/promotion path so full ledger objects are not retained in memory.
- `GET /api/imports/quality` summarizes completed jobs, failed jobs, processed rows, error rate, and top error columns.

## Reconciliation Observability

Each reconciliation run records:

- `business_date`
- `provider`
- `scope_currency`
- `cutoff_timezone`
- `settlement_grace_days`
- `refund_tolerance_amount`
- `total_orders`
- `total_payments`
- `matched_count`
- `exception_count`
- `result_count`
- `duration_ms`
- `rule_version`
- `dataset_snapshot`
- `config_hash`

These metrics make the run comparable over time and give a reviewer clear signals for throughput and operational quality.

Runs are asynchronous through the REST API. The run record exposes progress, cancellation state, and failure message so an operations UI does not need to keep a request open during reconciliation.

Micrometer timers and counters are also emitted for imports and reconciliation runs. Actuator exposes health, metrics, and Prometheus scraping endpoints.

## Performance Boundaries

The demo is designed for a realistic local portfolio dataset: 50,000 orders and 48,000 payments. For production-scale files, the next backend upgrades would be:

- stream CSV rows into staging tables;
- validate with database constraints plus row-level error capture;
- atomically swap staged ledgers after validation;
- partition reconciliation results by run date;
- add run-level timing per rule;
- expose Prometheus metrics for import/reconciliation latency.

## API Boundaries

Controllers expose DTOs only. Domain entities remain inside the service/repository layer. This keeps persistence details out of the React dashboard and OpenAPI contract.

## Reliability Boundaries

- Failed CSV validation does not replace active ledgers.
- Duplicate completed imports return the original job response instead of reprocessing.
- Same-type imports and ledger promotion are guarded to avoid overlapping writes.
- Reconciliation execution uses an app-level lock and returns conflict responses for overlapping runs.
- Reconciliation runtime failures are recorded as failed runs and audited.
- Started reconciliation runs support cancellation between major phases.
- Exception operations are tracked separately from reconciliation classifications.
- Exception workflow transitions are stored as immutable event rows.
- Resolving or waiving an exception requires a resolution reason.
- Exception CSV exports stream paged results and sanitize spreadsheet formula payloads before escaping.
