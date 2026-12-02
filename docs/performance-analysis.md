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

Phase 4A.1 removed a remaining nested traversal. A JVM thread sample captured during the original 50K run showed `ReconciliationEngine.latestSettlement` scanning the entire settlement map. The engine now visits the buckets of the affected payment IDs. It still chooses the latest timestamp across linked captures.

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

Use `scripts/benchmark_demo.py` with a running backend and an isolated PostgreSQL database. The benchmark replaces the four ledger tables using the supplied CSVs.

For runs after Phase 2A, supply an operator account for that stack through `LEDGERPULSE_USERNAME` and `LEDGERPULSE_PASSWORD`. The client signs in and handles the session and CSRF automatically.

```bash
python scripts/benchmark_demo.py --data-dir sample-data/demo-small --timeout 30 --poll-interval 0.25
python scripts/benchmark_demo.py --skip-import
```

The default reconciliation deadline is 120 seconds and includes submission and polling. The default poll interval is 250 ms. A completed run must agree with the result counts persisted for its run ID. The script also checks imported row counts and, for the checked-in small fixture, the expected status breakdown. Failed, cancelled, timed-out and inconsistent runs exit nonzero. A client timeout leaves the server run available for inspection by ID when submission returned one.

The JSON report separates POST latency (`acceptanceMs`), elapsed time until the client observes a terminal state (`clientMs`), and the backend run duration (`serverMs`). Client elapsed time includes worker scheduling and polling delay.

### Small-fixture baseline

On 1 December 2026, two consecutive invocations of the small-fixture command above completed on a disposable loopback PostgreSQL 16.16 cluster with Flyway V1–V7. The Java 21.0.2 backend used a 2 GiB heap limit and the default 1-second worker poll. The client ran Python 3.10.9 on Windows build 26300 with an Intel Core i5-1135G7 and eight logical processors. The first invocation followed the health check on a fresh app and database. The second used the same running stack and reimported the fixture.

| Run | Orders | Payments | Refunds | Settlements | Matched | Exceptions | Total results | POST | Terminal observed | Backend execution |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 5 | 6 | 1 | 5 | 1 | 5 | 6 | 91.15 ms | 1,187 ms | 92 ms |
| 2 | 5 | 6 | 1 | 5 | 1 | 5 | 6 | 26.93 ms | 579 ms | 40 ms |

Both runs persisted one result in each of these categories: matched, amount mismatch, duplicate payment, orphan payment, refund mismatch and unmatched order. Settlement delayed had zero results. The timings describe these two runs on this local stack.

### Phase 4A.1 benchmark ladder

The earlier 50K attempt stopped observing after 60 seconds with no terminal result. Phase 4A.1 used a 240-second reconciliation deadline and checked the completed run. Each version started in its own fresh database in the same disposable PostgreSQL cluster and ran 10K before 50K. The optimized version also attempted the 100K stretch. The single samples per version share the same imported bytes and rule configuration. OS cache and background load were uncontrolled.

The host was Windows build 26300 on an Intel Core i5-1135G7 with eight logical processors and 7,987 MiB visible RAM. The server used Java 21.0.2, `-Xms128m -Xmx1200m -XX:ActiveProcessorCount=4` and a one-second reconciliation poll. PostgreSQL 16.16 was on loopback with 64 MiB shared buffers, 8 MiB work memory, and fsync, synchronous commit and full-page writes enabled. Both versions used the same development SQL logging. Kafka and AI were disabled. Python 3.10.9 used the authenticated HTTP endpoints.

For each size, import timing covers four client upload requests, excluding generation and CSV row counting. Backend reconciliation timing covers claimed work through terminal state construction. Client completion includes admission, polling, scheduling and commit visibility. Import throughput uses all four files. Reconciliation throughput uses persisted results, including orphans. Peak JVM working set is the maximum sampled at 500 ms intervals across imports and reconciliation. PostgreSQL, Python and OS memory are excluded from that column.

Generate and verify a tier on the disposable stack. Substitute the order and payment counts for the other tiers. Use an unscoped run with UTC cutoff, zero grace and zero refund tolerance.

```bash
python scripts/generate_sample_data.py --orders 50000 --payments 48000 --seed 20260607 --expected-breakdown --output /tmp/ledgerpulse-50k
python scripts/benchmark_demo.py --base-url http://127.0.0.1:5189 --data-dir /tmp/ledgerpulse-50k --expect-breakdown /tmp/ledgerpulse-50k/expected-breakdown.json --timeout 240 --poll-interval 0.25
```

The fixture assigns disjoint order anomaly families and orphan payments across four currencies and three providers. The manifest records intended counts by rule, including both currency and amount drift under `AMOUNT_MISMATCH`. The runner verifies all imported rows, terminal completion, the run's input/result counters and all seven persisted status counts. The exact file sizes, row counts, SHA-256 digests and timings are recorded with the benchmark artifacts.

On Windows, sample `(Get-Process -Id $backendPid).WorkingSet64` every 500 ms during each complete benchmark command and divide the maximum by 1 MiB. To verify unchanged persisted rows between versions, run this query on each benchmark database with its returned run ID.

```sql
select count(*), md5(string_agg(
    jsonb_build_array(order_id, payment_id, status, mismatch_amount, currency, actual_settlement_at, reason)::text,
    chr(10) order by order_id nulls first, payment_id nulls first, status))
from reconciliation_results where run_id = :run_id;
```

| Orders/payments | Engine | Imported rows | Import wall (s) | Import rows/s | Reconciliation server / client (s) | Results/s | Matched / exceptions | Sampled JVM peak (MiB) |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 10,000 / 9,600 | Original | 29,350 | 25.286 | 1,160.71 | 14.711 / 16.343 | 686.56 | 8,830 / 1,270 | 568.4 |
| 10,000 / 9,600 | Indexed lookup | 29,350 | 23.384 | 1,255.12 | 9.226 / 11.266 | 1,094.73 | 8,830 / 1,270 | 453.7 |
| 50,000 / 48,000 | Original | 146,649 | 84.229 | 1,741.07 | 221.815 / 227.515 | 227.67 | 44,151 / 6,349 | 591.1 |
| 50,000 / 48,000 | Indexed lookup | 146,649 | 87.494 | 1,676.10 | 37.349 / 41.703 | 1,352.11 | 44,151 / 6,349 | 658.9 |
| 100,000 / 96,000 | Indexed lookup | 293,299 | 139.361 | 2,104.60 | 88.063 / 96.828 | 1,146.91 | 88,301 / 12,699 | 1,027.3 |

Every measured run completed with zero import errors and the expected persisted breakdown. At 50K, server execution was **5.94× faster** and import time varied between runs. The 10K and 50K paired result digests matched across versions. Those digests cover order/payment IDs, status, mismatch, currency, settlement time and reason. The 250K stress tier was deferred given the laptop's memory pressure and the measured 100K working set.

`EXPLAIN (ANALYZE, BUFFERS)` after the stretch showed a 14.730 ms sequential read of 100K orders and a 71.003 ms seven-status aggregate for the latest run. These warm plans exclude network transfer and Hibernate hydration. The unscoped run still loads the ledger and saves results and cases in one work transaction. A separate worker sample showed Hibernate identity insertion at 70% progress. Indexes, batching, fetching, memory limits and transaction boundaries were left in place. [Measured runs and plans](benchmarks/phase-4a-1.json)

### Regression reproduction

From `backend`, use Java 21 and Maven 3.9.11 to run `mvn test`. The default suite passed 19 unit/property methods, one configuration method and 44 integration methods, with 30 opt-in skips. Reuse the compiled tests for PostgreSQL by pointing `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` at a fresh disposable database and setting `SPRING_DATASOURCE_DRIVER_CLASS_NAME=org.postgresql.Driver`. Use a separate database per class.

```powershell
mvn surefire:test "-Dtest=ReconciliationLifecycleTest" "-Dspring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect"
mvn surefire:test "-Dtest=ResolutionWorkflowTest" "-Dspring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect"
```

All 12 PostgreSQL 16.16 repeat executions passed. Count these as repeat verification of the same test methods. From `frontend` run `npm run build`, then with the existing isolated Chromium tooling and preview running, run `node frontend/scripts/landing-smoke.cjs --preview-only` from the repository root. Both passed. The Chromium check exercised all three public previews at four widths. [Prior full browser verification](PROGRESS.md#phase-3c4-showcase-and-frontend-handoff--2-december-2026)

## What To Discuss In A Review

The important engineering choices are not just raw speed. The system demonstrates deterministic rule priority, immutable run results, batch import safety, and metrics that make performance regressions visible.
