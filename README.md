# LedgerPulse

LedgerPulse imports order, payment, refund and settlement ledgers, runs deterministic reconciliation, and connects exceptions to evidence, chronological replay, advisory AI and controlled synthetic corrections. Operations retains CSV imports, reconciliation runs, exception review and authorized audit access.

The public showcase illustrates duplicate capture, excess refund and overdue settlement. Its launch action preselects the scenario in an isolated analyst workspace. Run Scenario Lab to generate actual case evidence. Independent approval and execution demonstrations use separate authorized accounts in private synthetic training. Overdue settlement can be waived administratively and remains financially unresolved. [Authentication and training setup](docs/security.md)

The public deployment uses **offline fixture AI**, **ephemeral local report storage** and a broker-disabled profile. Public demos have analyst access. Live Bedrock, S3 and Lambda verification and live model accuracy are pending. [Release settings](docs/security.md#public-deployment)

The public site uses Vercel Hobby, Render Free and Neon Free. The landing page loads independently of the backend, which can sleep and wake when a visitor launches the demo. The public deployment has three demo slots. A new admission can reclaim an expired workspace after its grace period. [Open LedgerPulse](https://ledgerpulse-v2.vercel.app) · [Deployment, rollback and shutdown](docs/deployment.md)

Visitors can create a personal analyst workspace while a sign-up slot is available. They can sign in with their email, edit their display name and change their password. Remembered devices last up to 30 days. Email addresses remain unverified and email recovery is unavailable. Guests can still launch the isolated demo. [Account access and session security](docs/security.md#public-accounts-and-persistent-access)

## Problem

Billing teams often need to reconcile internal orders against external payment provider records and settlement files. The hard cases are not just missing rows: duplicate captures, delayed settlements, refund inconsistencies, currency drift, amount mismatches, and timezone cutoff behavior all create operational exceptions that need traceability.

This project models that workflow as a realistic public demo without using any private employer, client, or production-system details.

## Business Context

The demo assumes a platform that records customer orders internally while one or more payment providers send separate payment, refund, and settlement CSV files. Reconciliation produces a run-specific result set so operations teams can compare daily runs, export exceptions, and audit import activity.

## Dataset Design

The generator creates four CSV files:

- `orders.csv`
- `payments.csv`
- `refunds.csv`
- `provider_settlements.csv`

Default generated volume:

- 50,000 orders
- 48,000 payment records
- Refund records
- Duplicate payment records
- Amount mismatches
- Currency mismatches
- Delayed settlements
- Timezone cutoff cases
- Missing payments
- Orphan payments without matching orders

A small readable fixture is included in `sample-data/demo-small/`. The full dataset is generated locally with the Python scripts.

## Reconciliation Rules

Each run assigns one reconciliation status per order-level result or orphan provider record:

- `MATCHED`: order, payment, refund, and settlement data align.
- `UNMATCHED_ORDER`: an order has no provider payment.
- `ORPHAN_PAYMENT`: a provider payment references no known order.
- `AMOUNT_MISMATCH`: payment amount or currency differs from the order ledger.
- `DUPLICATE_PAYMENT`: more than one payment record exists for one order.
- `REFUND_MISMATCH`: refund amount, currency, or payment reference is inconsistent.
- `SETTLEMENT_DELAYED`: provider settlement arrived after the expected settlement date, or no settlement arrived by the expected date.

Rule priority is explicit in the backend engine: missing and duplicate records are classified before amount, refund, and settlement checks so operational ownership stays clear.

## Architecture

```text
CSV files
  |
  v
Spring Boot Import API --> PostgreSQL ledger tables
  |                              |
  v                              v
Audit log                 Reconciliation engine
                                 |
                                 v
                     Reconciliation runs/results
                                 |
                                 v
React operations dashboard <-- REST API / CSV export
```

## Tech Stack

- Backend: Java 21, Spring Boot, Spring Data JPA, Flyway, OpenAPI/Swagger
- Database: PostgreSQL
- Frontend: React, TypeScript, Vite, lucide-react
- Data generation: Python standard library
- Local development: Docker Compose
- Observability: Spring Boot Actuator, Micrometer, Prometheus endpoint, structured logs
- Tests: JUnit 5, Spring Boot integration tests, MockMvc contract tests, jqwik property tests, optional Testcontainers PostgreSQL migration test

## Screenshots

- Hosted account access [desktop](docs/design/authentication/sign-in-1440.png), [mobile](docs/design/authentication/sign-in-390.png) and [create account](docs/design/authentication/create-account-390.png), plus the [studio profile](docs/design/authentication/profile-1440.png) and [Operations profile](docs/design/authentication/operations-profile-390.png)
- Hosted [transaction graph](docs/design/post-deployment/hosted-case-graph-1440.png), [desktop Operations](docs/design/post-deployment/operations-1440.png) and [mobile Operations](docs/design/post-deployment/operations-390.png)
- [Public showcase desktop](docs/design/phase-3c-4/landing-1440.png) and [mobile](docs/design/phase-3c-4/landing-390.png)
- [Resolution Sandbox](docs/design/phase-3c-4/sandbox-1440.png), [independent approval](docs/design/phase-3c-4/approval-390.png) and [case activity](docs/design/phase-3c-4/activity-1440.png)

## How To Run Locally

Configure an operator account or enable isolated demos before starting the app. The import and benchmark scripts also need `LEDGERPULSE_USERNAME` and `LEDGERPULSE_PASSWORD` in their own environment. [Local authentication setup](docs/security.md#local-configuration-and-hosting)

Start the app:

```bash
docker compose up --build
```

Open:

- Frontend: http://localhost:5173
- Backend API: http://localhost:8080
- Swagger UI: http://localhost:8080/swagger-ui.html

Generate, import, and reconcile the default full dataset:

```bash
python scripts/bootstrap_demo.py
```

Run the scripts separately:

```bash
python scripts/generate_sample_data.py --output sample-data --orders 50000 --payments 48000
python scripts/import_sample_data.py --data-dir sample-data --run
```

Import the small fixture instead:

```bash
python scripts/import_sample_data.py --data-dir sample-data/demo-small --run
```

Run a simple local benchmark after the backend is up:

```bash
python scripts/benchmark_demo.py --data-dir sample-data
python scripts/benchmark_demo.py --skip-import
```

On isolated PostgreSQL 16.16, the seeded 50,000-order / 48,000-payment run persisted 50,500 results with all seven expected status counts. Indexing settlement lookup by payment ID reduced server execution from 221.815 s to 37.349 s in a paired local run with identical persisted results. The 100,000-order / 96,000-payment stretch persisted 101,000 results in 88.063 s of server execution. These are single samples on the same Windows laptop. [Method, import timings and artifacts](docs/performance-analysis.md#phase-4a1-benchmark-ladder)

An earlier local Kafka replay recorded 10,000 deliveries, 9,990 duplicates ignored and zero additional financial postings. The authorization matrix blocked 36 of 36 attempts. All 100 offline investigation fixtures passed mechanical checks. Live model accuracy awaits a Bedrock evaluation. [Kafka replay](docs/kafka-outbox.md) · [Authorization and evaluation](docs/investigation-evaluation.md)

In a controlled interruption, a ready standby marked an interrupted job failed in 1.055 s, with zero committed results from that attempt and an unchanged ledger. A separate cold launch reached service readiness in 29.929 s. [Recovery setup and measurements](docs/reliability-and-recovery.md#measured-recovery-on-isolated-postgresql)

## API Overview

- `POST /api/imports/{type}` imports a CSV file. Types: `orders`, `payments`, `refunds`, `provider-settlements`. Optional `sourceBatchId` acts as an idempotency key.
- `GET /api/imports` lists recent import jobs.
- `GET /api/imports/{jobId}/errors` returns the first 100 row-level CSV validation errors.
- `GET /api/imports/quality` returns import quality counters, error rate, and top error columns.
- `POST /api/reconciliation-runs` starts an asynchronous reconciliation run. Optional JSON fields: `businessDate`, `provider`, `currency`, `cutoffTimezone`, `settlementGraceDays`, and `refundToleranceAmount`.
- `GET /api/reconciliation-runs/{runId}` returns run progress, scope, rule configuration, counters, and error state.
- `POST /api/reconciliation-runs/{runId}/cancel` requests cancellation for a started run.
- `GET /api/reconciliation-runs/latest` returns the latest run.
- `GET /api/dashboard/summary` returns summary cards and status breakdown.
- `GET /api/dashboard/exceptions` returns paginated exception rows with `status`, `operationalStatus`, and `search` filters.
- `PATCH /api/dashboard/exceptions/{resultId}` assigns, annotates, resolves, or waives an operational exception.
- `GET /api/dashboard/exceptions/{resultId}/events` returns exception workflow history.
- `GET /api/dashboard/exceptions/export` streams the filtered exception report as CSV, including workflow state.
- `GET /api/audit-logs` returns recent audit events.
- `GET /actuator/prometheus` exposes Prometheus-format metrics.

Financial endpoints require an authenticated session. Workflow mutations record the server-authenticated actor. [Authentication API and roles](docs/security.md)

## Tests

Backend:

```bash
cd backend
mvn test
```

Frontend:

```bash
cd frontend
npm ci
npm run build
```

The backend test suite covers duplicate payment, amount mismatch, missing payment, refund mismatch, orphan payment, row-level CSV import errors, and one persisted reconciliation run with metrics.

The browser smoke sequence covers the showcase, isolated demo and sign-in, evidence and AI, independent approval, verified correction, Kafka activity and local report receipts. Run it against disposable PostgreSQL with the separate training accounts and local artifacts. [Commands and release checklist](docs/PROGRESS.md#phase-3c4-showcase-and-frontend-handoff--2-december-2026)

Optional PostgreSQL migration verification with Testcontainers:

```bash
cd backend
mvn -Dtestcontainers.enabled=true -Dtest=PostgresMigrationTest test
```

## Backend Engineering Notes

Additional reviewer-focused notes are included:

- [Run-based reconciliation ADR](docs/adr/0001-run-based-reconciliation-results.md)
- [Import validation ADR](docs/adr/0002-import-validation-and-ledger-replacement.md)
- [Reconciliation rules](docs/reconciliation-rules.md)
- [Backend engineering notes](docs/backend-engineering-notes.md)
- [Database model](docs/database.md)
- [Import staging and idempotency](docs/import-staging-and-idempotency.md)
- [Performance analysis](docs/performance-analysis.md)
- [Query performance notes](docs/query-performance.md)
- [Reliability and recovery](docs/reliability-and-recovery.md)
- [Security notes](docs/security-notes.md)

The repository also includes GitHub Actions CI for backend tests, frontend build, and Python script compilation.

## Advanced Backend Coverage

| Capability | Where to look |
| --- | --- |
| Large-file import strategy | two-pass streaming validation/persist in `CsvImportService`, `import_staging_batches`, `docs/import-staging-and-idempotency.md` |
| Reconciliation performance | `ReconciliationEngine`, `docs/performance-analysis.md` |
| Benchmarking | `scripts/benchmark_demo.py` |
| Import idempotency | `file_hash`, `source_batch_id`, `idempotency_key`, `CsvImportServiceIntegrationTest` |
| Failure recovery | failed import jobs, failed reconciliation runs, exception workflow audit log, `docs/reliability-and-recovery.md` |
| Operational exception workflow | `OPEN / INVESTIGATING / RESOLVED / WAIVED`, assignee, note, resolution reason, `PATCH /api/dashboard/exceptions/{resultId}` |
| Workflow history | `exception_workflow_events`, `GET /api/dashboard/exceptions/{resultId}/events`, authenticated actor |
| Async run lifecycle | `STARTED / COMPLETED / FAILED / CANCELLED`, progress, cancellation, and active-run lock in `ReconciliationService` |
| Scoped reconciliation | optional business date, provider, currency, cutoff timezone, settlement grace days, and refund tolerance |
| Run reproducibility | `rule_version`, `dataset_snapshot`, scope fields, and `config_hash` on reconciliation runs |
| Concurrency control | `app_locks`, same-type import guard, ledger promotion lock, reconciliation execution lock |
| Data quality reporting | `GET /api/imports/quality`, dashboard import quality panel |
| PostgreSQL confidence | Flyway migrations and optional `PostgresMigrationTest` with Testcontainers |
| Property-based testing | `ReconciliationEnginePropertyTest` |
| API contract testing | `DashboardApiContractTest` |
| Metrics | Actuator, Micrometer timers/counters, `/actuator/prometheus` |
| Structured logging | import and reconciliation service event logs |
| CSV security | spreadsheet formula escaping in export and contract test |
| Streaming export | `StreamingResponseBody` CSV export with paged result reads |
| OpenAPI polish | Swagger UI annotations on import, reconciliation, dashboard, and audit controllers |

## What This Project Demonstrates

- Clean backend package structure and service boundaries
- Deterministic reconciliation rule design
- Linear-time matching strategy using maps and sets instead of nested scans
- Import job, reconciliation run, result, and audit persistence
- Idempotent imports with SHA-256 file hash / source batch key
- Two-pass streaming CSV validation and batch persistence with staging-table design direction
- Row-level import validation error capture
- Data quality reporting for failed rows and top error columns
- Run duration, import duration, counters, Prometheus metrics, and structured logs
- Failure recovery semantics for import validation, reconciliation runs, and exception operations
- Operational exception workflow with assignment, notes, resolution reasons, and audit events
- Async reconciliation lifecycle with progress, cancellation, conflict handling, and app-level execution locks
- Scoped reconciliation by business date, provider, currency, and cutoff timezone
- Configurable settlement grace and refund tolerance rules captured in the run config hash
- Exception workflow history with operator attribution
- Streaming CSV export for large exception reports
- Rule version, dataset snapshot, scope, and config hash for reconciliation run reproducibility
- Practical REST API design with DTOs
- OpenAPI annotations and MockMvc API contract tests
- Operational exception workflow and CSV export
- CSV export hardening against spreadsheet formula injection
- Realistic synthetic data generation at meaningful volume
- Focused unit, integration, property-based, contract, and optional Testcontainers testing
- Local benchmark script for import/reconciliation timing
- Dockerized local development with PostgreSQL

## Portfolio Note

This is a sanitized public demo using synthetic data. It does not mention or reproduce any real employer, client, private system, confidential workflow, or production dataset.
