# Scenario lab and case inbox

Use an authenticated session and the session's CSRF header for writes. The backend selects the workspace from the principal. [Authentication and workspace API](security.md)

## Scenario execution

| Scenario | Generated records | Expected reconciliation exception |
| --- | --- | --- |
| `DUPLICATE_PAYMENT` | One order, two full captures and both settlements | `DUPLICATE_PAYMENT` |
| `MISSING_SETTLEMENT` | One order, one capture, and a due date in the past with no settlement | `SETTLEMENT_DELAYED` |
| `DUPLICATE_REFUND` | One settled capture and two full refunds with distinct refund IDs | `REFUND_MISMATCH`. The engine detects a total above the capture amount. |

The seed controls the USD purchase amount. Fixed dates and scenario rules determine the remaining values. Every execution gets a UUID, and its records use a namespace derived from that UUID. The duplicate-refund scenario models an over-refund. Duplicate refund identifiers and duplicate refunds within the capture amount are outside that rule.

| Endpoint | Contract |
| --- | --- |
| `GET /api/scenarios` | Lists scenario codes, descriptions and expected reconciliation classifications. |
| `POST /api/scenarios/executions` | Available in isolated demos and opt-in private training. Send `Idempotency-Key` and a JSON body such as `{"scenario":"DUPLICATE_PAYMENT","seed":42}`. Returns 202 with execution UUID, run ID and current status. The same workspace key and payload return the same execution. A different payload under the same key or another active run returns 409. Named accounts using the default operator ledger receive 403. |
| `GET /api/scenarios/executions/{id}` | Returns the execution's seed, rule expectation, run ID, status, result count, failure reason, requester and creation time. Poll until `COMPLETED`, `FAILED` or `CANCELLED`. |

The request appends records, enqueues reconciliation and records the execution in one transaction. The worker selects only that execution's records and publishes cases, results and completion in one transaction. Missing or unexpected inputs fail the run. Cancellation uses the existing run endpoint. Generated rows remain in the demo ledger after cancellation or failure. Regular CSV replacement remains available. There is no scenario reset endpoint.

## Case inbox

| Endpoint | Contract |
| --- | --- |
| `GET /api/cases` | Filters by `status`, `severity`, discrepancy `type`, `assignee` and `scenarioId`. Page defaults to 0 and size to 20, with a maximum of 100. Returns `items`, `page`, `size`, `totalElements`, and `totalPages`. |
| `GET /api/cases/{id}` | Returns the UUID, title, severity, status, assignee, discrepancy reason, first run and result IDs, optional scenario execution ID, creator and timestamps. |
| `PATCH /api/cases/{id}` | Update title, severity (`MEDIUM` or `HIGH`), status (`OPEN` or `INVESTIGATING`) or assignee. Omitted fields keep their values. Send an empty assignee string to clear assignment. Named assignments must use a configured operator account. A demo visitor can assign their own case to their own server-issued username. |
| `GET /api/cases/{id}/evidence` | Returns historical numeric record IDs, business identifiers, kinds, amounts, currencies and event timestamps. Numeric record IDs describe the original observations. |
| `GET /api/cases/{id}/graph` | Returns `caseId`, `runId`, optional `scenarioId`, `nodes`, `edges` and `coverage`. |
| `GET /api/cases/{id}/activity` | Returns asynchronously projected correction events with event ID, resolution ID, action and occurrence time. Query `page` and `size` (default 20, maximum 100). [Delivery and freshness](kafka-outbox.md) |
| `GET /api/cases/{id}/evidence-packet` | Returns a bounded, workspace-scoped packet and version for advisory investigation. [Packet and validation contract](ai-investigation-foundation.md) |
| `GET /api/cases/{id}/timeline` | Returns the same case identifiers and coverage, plus `items`, `page`, `size`, `totalElements` and `totalPages`. Page defaults to 0 and size to 50, with a maximum of 100. |
| `GET /api/cases/{id}/notes` | Returns a paginated chronological list of notes. |
| `POST /api/cases/{id}/notes` | Send `{"body":"..."}` with 1–2,000 characters. Returns 201 with note UUID, body, time and authenticated author. |

Cases reuse the source exception's operational status and assignee. A case with a financially verified correction also returns `verifiedResolutionId`. Managers can record administrative waivers. Unknown and foreign case, evidence and scenario URLs return 404.

The inbox keeps the first committed occurrence for a given discrepancy and evidence fingerprint. Reprocessing those rows keeps the existing case. A ledger replacement can create new row identities and therefore new findings. Cases keep their original evidence snapshot and remain readable after a ledger is replaced. Historical runs from before V10 remain accessible through the existing run API. Cases appear when reconciliation observes a finding under V10.

## Evidence graph and replay

Graph nodes expose `id`, `type`, `label`, `amount`, `currency`, `status`, `timestamp`, `expectedSettlementDate`, `evidenceId` and `anomalies`. For financial nodes, `KIND:recordId` addresses the same record in the case's evidence snapshot. `EXCEPTION:sourceResultId` identifies the committed finding and `AUDIT:id` identifies a recorded event. The exception amount is the recorded mismatch, which can be zero even for an anomaly. Monetary values in these two APIs are decimal strings.

Edges have `id`, `source`, `target` and `type`. `ORDER_PAYMENT`, `PAYMENT_REFUND` and `PAYMENT_SETTLEMENT` require an explicit parent identifier and a unique matching node in the snapshot. `EXCEPTION_EVIDENCE` links the finding to its evidence. `CASE_CONTEXT` links a recorded audit event to the finding's case, run or scenario context. Neither edge implies causality. V10 snapshots with no captured parent fields still show the evidence and finding links. The backend preserves their historical snapshots and case fingerprints.

Example node and edge fragments:

```json
{
  "nodes": [
    {"id":"PAYMENT:42","type":"PAYMENT","label":"PAY-42","amount":"120.50","currency":"USD","status":"OBSERVED","timestamp":"2025-01-01T10:01:00Z","expectedSettlementDate":null,"evidenceId":"PAYMENT:42","anomalies":["RELATED_TO_SETTLEMENT_DELAYED"]}
  ],
  "edges": [
    {"id":"ORDER_PAYMENT/ORDER:12/PAYMENT:42","source":"ORDER:12","target":"PAYMENT:42","type":"ORDER_PAYMENT"}
  ]
}
```

Timeline items expose `id`, `type`, `timestamp`, `provenance`, `evidenceIds`, `description`, `change` and `stateAfter`. `LEDGER_OBSERVATION` uses a timestamp stored on a captured ledger row. `RECORDED_AUDIT` uses the original audit event time and shows only allow-listed case activity, without audit messages or actor details. `DERIVED` anchors the exception observation at the persisted run finish time. A missing timestamp is `null` and sorts last. Ties use the event ID as a deterministic order, with no causal meaning.

```json
{
  "id":"observed:PAYMENT:42",
  "type":"PAYMENT_OBSERVED",
  "timestamp":"2025-01-01T10:01:00Z",
  "provenance":"LEDGER_OBSERVATION",
  "evidenceIds":["PAYMENT:42"],
  "description":"Observed payment PAY-42.",
  "change":{"bucket":"PAYMENT","currency":"USD","amount":"120.50"},
  "stateAfter":[{"currency":"USD","ordered":"120.50","paid":"120.50","refunded":"0","settled":"0","netCaptured":"120.50"}]
}
```

Replay sums dated evidence separately by currency with decimal arithmetic. `netCaptured` is observed payments minus observed refunds. Running totals include earlier pages. Unknown-time entries have no change or state. Missing amount or currency also excludes a row from the totals. These totals describe the visible case evidence and cannot reconstruct a ledger balance, a settlement that was never recorded, or unseen historical records.

Both endpoints select at most 200 evidence rows and 50 related audit events. Coverage reports `omittedEvidence`, `auditTruncated` and `unreplayableEvidence`. Timeline pagination counts the bounded projection. The graph and replay use persisted evidence and workspace-scoped events. A foreign case ID returns 404.

## Resolution simulation and execution

| Generated discrepancy | Available action and projected effect |
| --- | --- |
| Duplicate payment | `REVERSE_DUPLICATE_CAPTURE` posts two full negative amounts referencing capture P2 and its settlement S2. At purchase amount A, effective captures and settlements both move from 2A to A. The original capture and settlement remain available as evidence. |
| Refund mismatch | `REVERSE_DUPLICATE_REFUND` posts one negative refund referencing R2. Effective refunds move from 2A to A and net captured from −A to zero. The original settlement stays recorded. |
| Missing overdue settlement | No executable proposal. Recording a settlement today would still be late under the source run's rules. The case can remain open or receive a manager's administrative waiver. |

All amounts are denominated in the case currency. The current fixtures use USD. These actions model bookkeeping reversals inside a synthetic workspace. A corrected balance makes no claim about cash movement at a provider. Current rows must reproduce the original finding, including row identities and captured links. Imported cases, incomplete legacy snapshots, closed cases and mismatched evidence cannot produce executable proposals.

| Endpoint | Contract |
| --- | --- |
| `GET /api/cases/{id}/resolution-actions` | Returns `actions` and `validation`. An empty array includes the reason. |
| `POST /api/cases/{id}/resolution-simulation` | No body. Read-only. Returns `caseId, supported, validation, action, version, evidenceIds, postings, before, after, discrepancy`. Each posting has `kind, sourceRow, evidenceId, amount, currency`. Each state has `currency, ordered, paid, refunded, settled, netCaptured, classification`. An unavailable proposal has a null version and after-state. |
| `POST /api/cases/{id}/resolutions` | Submit `{"version":"<simulation digest>"}` with an `Idempotency-Key` of 1–128 characters. Returns 201 with the persisted request. Repeating the same actor, case, version and key returns that request. Conflicting key reuse returns 409. |
| `GET /api/cases/{id}/resolutions?page=0&size=20` | Newest-first array of request summaries with ID, status, requester and creation time. Maximum page size is 100. |
| `GET /api/resolutions/{id}` | Returns `id, caseId, status, requester, proposal, history`. History contains ordered `status, actor, reason, at` entries. The proposal remains inspectable after replacement of the ledger. |
| `POST /api/resolutions/{id}/approve` or `/reject` | Independent manager, submitted requests only. Send `{"reason":"Reviewed both captured amounts."}` (1–500 characters). Approval revalidates the simulation. |
| `POST /api/resolutions/{id}/cancel` | Requester only. Same reason body. Accepts submitted or approved requests. |
| `POST /api/resolutions/{id}/execute` | Manager, no body. The request UUID is the execution idempotency key. Returns the verified `EXECUTED` request, including on retry. |

Submission, decisions and execution return the complete request on success. Approval and execution return 409 if the workspace ledger revision or proposal inputs have changed. The requester can cancel the stale request and submit a fresh simulation. Rejected and cancelled requests are terminal. Access requires the usual workspace session and CSRF header for POST. Unknown and foreign IDs have the same 404 for callers authorized for the operation.

The graph, financial timeline and raw ledger totals continue to describe original observations. Resolution history describes the signed corrective postings and verified effective balances at execution time. Subsequent normal reconciliations read the effective ledger. Use `verifiedResolutionId` to distinguish verified financial resolution from operational closure.

The additive `discrepancy` object also appears inside HTTP request details under `proposal`. It includes `status, currency, basis, currentAmount, projectedAmount, absoluteReduction, percentageReduction, limitation`. Only a supported single-currency proposal with a comparable finding can produce amounts.

- `CAPTURED_MINUS_ORDERED` measures the magnitude of captured minus ordered, using the duplicate-payment rule. It counts the exposure once. A reversal of the linked settlement is a separate posting and does not add to the exposure.
- `REFUNDED_ABOVE_CAPTURED` measures excess refunds above the captured payment, floored at zero. It applies to a supported excess-refund proposal. The reconciliation engine still applies its configured tolerance when classifying the case.
- The same engine monetary rounding applies to each amount at two decimal places with `HALF_UP`. Reduction in currency units is current minus projected, with a negative result indicating worsening. Percentage is 100 times the reduction divided by the current amount, rounded to two places with `HALF_UP`. A zero current amount leaves the percentage null.
- A timing finding returns `NOT_APPLICABLE` when attributable to the simulated state. Unsupported or incomparable proposals return `UNAVAILABLE`. Neither supplies amounts. Currency is never combined across states. Zero monetary discrepancy alone does not determine the reconciliation classification.

The server derives the HTTP comparison from the simulation or immutable stored proposal. Stored proposal JSON, digest, comparison at execution and report bytes keep their existing formats. The studio decodes the monetary JSON tokens as decimal text.
