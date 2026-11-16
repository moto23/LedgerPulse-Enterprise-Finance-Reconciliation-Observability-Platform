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

The reconciliation service records a failed run if an unexpected runtime exception occurs during execution. That keeps the operational timeline intact instead of leaving a missing run with no explanation.

Only one reconciliation execution is allowed at a time in the local demo. The `app_locks` table protects the execution path from overlapping runs, and a started run can be marked for cancellation between major phases.

Each completed run stores:

- `rule_version`
- `dataset_snapshot`
- `config_hash`

These fields make a run explainable after the fact: reviewers can identify the rule set and source import jobs that produced a result.

## Exception Workflow Recovery

Operational exception state is separate from reconciliation status. `AMOUNT_MISMATCH` remains the system classification, while `OPEN`, `INVESTIGATING`, `RESOLVED`, and `WAIVED` represent the human workflow.

Resolving or waiving an exception requires a resolution reason. This prevents silent closure of billing exceptions and creates a useful audit trail for follow-up reviews.

Each workflow transition is stored in `exception_workflow_events`, including the previous state, next state, assignee change, note, resolution reason, actor, and timestamp. The demo UI sends `X-Operator-Id` so the audit trail looks like a real operations console while remaining public and synthetic.

## Concurrency Boundaries

The demo keeps concurrency controls simple and visible:

- same-type CSV imports are rejected while an import of that type is already started;
- ledger promotion is protected by an app-level lock;
- reconciliation execution is protected by an app-level lock;
- conflicting operations return HTTP 409 instead of silently racing.

## Operational Signals

The backend exposes:

- structured log events such as `event=import_started` and `event=reconciliation_finished`;
- Micrometer timers and counters for imports and reconciliation;
- Actuator health, metrics, and Prometheus endpoints.

These signals are intentionally simple but production-shaped: a team could wire them into dashboards and alerts without changing the domain model.
