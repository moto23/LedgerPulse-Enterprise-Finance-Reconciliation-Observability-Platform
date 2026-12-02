# Reliability and Recovery

## Failure Model

The demo treats billing operations as an auditable workflow:

- import jobs can complete or fail validation;
- reconciliation runs can complete or fail;
- reconciliation runs can be started asynchronously, inspected for progress, or cancelled;
- audit logs record imports, duplicate skips, validation failures, and reconciliation outcomes;
- run summaries persist counters and duration for post-run inspection.
- exception workflow updates are audited when operations teams assign, investigate, resolve, or waive a case.

## Import Recovery

When an import contains invalid rows, the active ledger table is not replaced. Operators can inspect:

- `GET /api/imports`
- `GET /api/imports/{jobId}/errors`
- `GET /api/imports/quality`

They can then correct the CSV and upload again with the same source batch ID or a new batch ID depending on upstream delivery semantics.

## Reconciliation Recovery

The start endpoint commits the `STARTED` run and its audit event before responding. A Spring scheduled worker polls the database every 1,000 ms by default, measured from the end of the previous poll. The database holds queued work while the application or worker is unavailable. Set `billing.reconciliation.poll-delay-ms` to change the interval or `billing.reconciliation.worker-enabled=false` to disable polling on an instance.

Workers use `FOR UPDATE SKIP LOCKED` on a permanent execution row. A worker holding that row commits the execution timestamp separately, then keeps the row lock through the results and terminal status commit. A subsequent worker can recover an attempted run only after the previous transaction has ended. This avoids time-based expiry of healthy work. A separate admission row serializes start requests and keeps the existing single-active-run constraint.

If a worker dies after marking execution, its results roll back and the next worker marks the run `FAILED` with an interruption reason. A pending cancellation takes precedence. The worker can pick up a queued run that never began. It does not rerun an attempted reconciliation because the ledgers may have changed. Runtime exceptions roll back the results transaction and record a terminal failure in a separate transaction. A database outage delays recovery until a poll can reach PostgreSQL and acquire the row lock.

Cancellation can commit during calculation and is checked under a run-row lock before results are written. If finalization holds that lock first, cancellation returns the committed terminal state. Progress remains visible between work phases. Terminal audit records use the original requester identity.

Stop older reconciliation workers before applying V7. V7 treats pre-upgrade `STARTED` rows as attempted. Review any legacy result rows attached to a failed run before using them. Migration preserves those historical rows.

Each completed run stores:

- `rule_version`
- `dataset_snapshot`
- `config_hash`

These fields make a run explainable after the fact: reviewers can identify the rule set and source import jobs that produced a result.

### Measured recovery on isolated PostgreSQL

Phase 4A.1 used two ready Java 21 workers on separate loopback ports with one disposable PostgreSQL 16.16 database. The harness locked the investigation cases table. PostgreSQL identified the specific worker blocked on that lock after writing results and publishing 70% progress. A separate transaction confirmed zero visible results for the attempted run before interrupting that worker.

| Measurement | Observed |
| --- | ---: |
| Kill command start to API-visible `FAILED` on the ready standby | 1,055.37 ms |
| Kill command return to API-visible `FAILED` | 584.81 ms |
| Separate cold launch, Spring-reported application startup | 27,504 ms |
| Separate cold launch to first HTTP health `UP`, with migrations | 29,929 ms |
| Concurrent recovery JVM launches to observed health `UP` | 52,959 ms / 53,793 ms |
| Prior Phase 1C forced interruption, relaunch to API-visible `FAILED` | 41.9 s |

The warm sample used the default 1,000 ms worker poll and 100 ms status observation. After PostgreSQL released the dead worker's transaction, the standby finalized the attempt as interrupted. Database checks confirmed zero committed results from that run, one failure audit row, identical ledger contents and unchanged case, reversal and prior-result counts. The warm sample met five seconds for this controlled two-worker scenario. It gives no cold restart or availability estimate. The earlier Kafka consumer restart and redelivery checks separately verified one committed activity and unchanged financial postings after redelivery. The 40.715 s replay interval covers duplicate processing across the benchmark. [Run artifact](benchmarks/phase-4a-1.json) · [Kafka evidence](kafka-outbox.md#reproduce-the-replay)

To reproduce on Windows, use a disposable loopback PostgreSQL database named `ledgerpulse_recovery` owned by the local test role `ledgerpulse_studio_smoke`. The gate expects passwordless access restricted to this isolated loopback cluster. Start two Java 21 instances bound to `127.0.0.1` on 5189 and 5190 with the default reconciliation worker enabled, one named analyst on both instances and Kafka and AI disabled. Set each app's JDBC URL to this database with `?ApplicationName=ledgerpulse-recovery-primary` or `?ApplicationName=ledgerpulse-recovery-standby`, respectively. Set `LEDGERPULSE_RECOVERY_JDBC_URL` to the same loopback JDBC URL without the query parameter. Use a new database and the benchmark client's local analyst credentials.

```powershell
python scripts/benchmark_demo.py --base-url http://127.0.0.1:5189 --data-dir sample-data/demo-small --timeout 30
python scripts/measure_recovery.py --primary-pid <primary-pid> --standby-pid <standby-pid> --jdbc-driver <postgresql-jdbc.jar> --confirm-disposable
```

The command forcibly terminates the confirmed owner of the blocked disposable listener. Shut down the survivor and disposable PostgreSQL instance after the measurement.

## Exception Workflow Recovery

Operational exception state is separate from reconciliation status. `AMOUNT_MISMATCH` remains the system classification, while `OPEN`, `INVESTIGATING`, `RESOLVED`, and `WAIVED` represent the human workflow.

Resolving or waiving an exception requires a resolution reason. This prevents silent closure of billing exceptions and creates a useful audit trail for follow-up reviews.

Each workflow transition is stored in `exception_workflow_events`, including the previous state, next state, assignee change, note, resolution reason, authenticated actor, and timestamp. The transition, workflow history and audit share a transaction within the caller's workspace. [Authentication and workspace API](security.md)

## Concurrency Boundaries

The demo keeps concurrency controls simple and visible:

- same-type CSV imports are rejected while an import of that type is already started;
- ledger promotion is protected by an app-level lock;
- reconciliation execution is protected by a database transaction lock;
- conflicting operations return HTTP 409 instead of silently racing.

## Operational Signals

The backend exposes:

- structured log events such as `event=import_started` and `event=reconciliation_finished`;
- Micrometer timers and counters for imports and reconciliation;
- Actuator health, metrics, and Prometheus endpoints.

These signals are intentionally simple but production-shaped: a team could wire them into dashboards and alerts without changing the domain model.
