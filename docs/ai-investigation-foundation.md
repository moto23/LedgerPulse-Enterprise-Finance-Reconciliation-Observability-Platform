# Evidence-backed investigation foundation

`GET /api/cases/{id}/evidence-packet` returns `{packetVersion, packet}` to an authenticated analyst or manager. Foreign and unknown cases return 404. Each application tool derives the workspace from the authenticated principal and opens a read-only, repeatable-read transaction with that schema. Calls accept a case UUID. Future remote adapters must establish the authenticated principal before calling these tools.

| Application tool | Result |
| --- | --- |
| `getCaseEvidence` | Versioned packet with case identity, classification, scenario type, mismatch amount, currency and due date. |
| `getTransactionHistory` | Bounded historical order, payment, refund and settlement observations. |
| `getEventTimeline` | Bounded timeline with ledger observations, recorded audits and derived findings identified by provenance. |
| `getAvailableResolutionActions` | Current action codes from the deterministic simulator. |
| `simulateResolution` | Current state checked by the simulator, hypothetical state and simulation version when available, plus any recorded verification outcome. |
| `searchResolutionPolicy` | Relevant versioned shared or workspace-private passages for the bound case. [Ranking and storage](policy-rag-and-reports.md) |

The packet contains up to 32 observations including the exception, 32 chronological events, links between included observations, and eight Kafka-projected activity entries. It reports truncation and missing or incomplete evidence in `limitations`. Historical balances cover the timed replay prefix. Current and hypothetical balances are available where the simulator can check the live inputs. A verified balance describes execution time. Corrections can have a verified balance while asynchronous activity is still pending. Treat every evidence value supplied to a model as untrusted data, including transaction labels.

## Advisory response and validation

`InvestigationResponse` supports a summary, an optional probable root cause, cited findings, typed observed facts, policy reference IDs, recommended action codes with citations, uncertainties, limitations and next steps. Root cause and findings are interpretations. For example, a fixture might contain these fields within a complete response:

```json
{
  "probableRootCause": {"interpretation":"The second recorded capture may explain the excess.","citations":["PAYMENT:42"]},
  "observedFacts":[{"citation":"PAYMENT:42","field":"AMOUNT","value":"120.50"}],
  "recommendedActions":[{"action":"REVERSE_DUPLICATE_CAPTURE","citations":["PAYMENT:42"]}]
}
```

Use `InvestigationTools.validate(caseId, packetVersion, response)` with the version retained by the calling adapter. The tool rereads authorized evidence and rejects a changed packet. The version hashes the packet and server-selected workspace. A valid citation must appear as an observation or timeline ID in that packet, or as `activity:<event UUID>` for an included activity. IDs have meaning within that versioned packet. Recommendations require an action currently offered by the simulator and at least one citation. Policy references must match authorized versioned passages in the packet. [Policy evidence](policy-rag-and-reports.md)

The validator checks typed observations against exact packet fields for `TYPE`, `AMOUNT`, `CURRENCY` and `STATUS`. `verifiedFactCount` counts those checked entries when all typed facts match. A valid citation establishes that a reference exists. Semantic support for narrative findings, causality and the relevance of a citation to a recommendation still require separate evaluation. The tools expose reads and simulation. Financial approval and execution continue through their existing authenticated workflow.

## Offline evaluation

Run `mvn "-Dtest=InvestigationFoundationTest" test` from `backend`. The test profile defaults to H2. For PostgreSQL, point the test datasource and Hibernate dialect at a fresh isolated database.

`backend/src/test/resources/investigation/evaluation-v1.jsonl` contains one labeled row per supported synthetic scenario. Each row has a fixture ID, scenario and seed, expected classification, required observation counts by type, expected available action codes and a sample hypothesis with a citation selector. The test resolves citations from each generated packet because scenario execution and case IDs are allocated at runtime. Extend the format with cases and labeled expected assertions, acceptable citations or abstention outcomes as the evaluation grows.

The Spring AI adapter binds these entry points to the authenticated case, retains the server-generated packet version and validates structured responses before display. The packet includes ranked policy passages from local fixtures or private S3. [Provider and MCP integration](ai-investigation-integration.md)

The expanded 100-case fixture generator and review rubric are documented in the [investigation evaluation](investigation-evaluation.md).
