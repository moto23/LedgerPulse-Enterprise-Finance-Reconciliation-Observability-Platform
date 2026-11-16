# ADR 0001: Store Reconciliation Results As Run-Based Snapshots

## Status

Accepted

## Context

Billing reconciliation is an operational process, not only a current-state query. Teams need to answer what was imported, which rules ran, how many exceptions existed, and what changed between runs.

## Decision

The system stores each reconciliation execution in `reconciliation_runs` and writes immutable result rows to `reconciliation_results` with a `run_id`.

## Consequences

- Operators can audit historical runs and export the exact exception set from a run.
- Dashboard queries can default to the latest run while still supporting explicit run IDs.
- Storage grows with each run, so production systems would need retention policies, partitioning, or archival jobs.
