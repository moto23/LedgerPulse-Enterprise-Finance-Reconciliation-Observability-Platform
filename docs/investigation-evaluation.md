# Investigation and authorization evaluation

## Dataset and runner

The v2 generator lives in `InvestigationEvaluationTest`. It creates fresh cases through the synthetic scenario API and the real reconciliation worker. The test uses an isolated in-memory database for every run and mutates fixture records only. It exports the generated packet and labels together so reviewers can resolve the actual evidence IDs allocated during that run.

The 100 cases combine ten families with ten deterministic seeds and variations each. The first three cases form the live smoke sample.

| Family | Distinguishing condition |
| --- | --- |
| Full duplicate capture | Two paired full captures and settlements. The capture correction is available. |
| Full duplicate refund | Two full refunds. The refund correction is available. |
| Overdue settlement | No observed settlement after varied expected dates. |
| Unequal capture | A second capture exceeds the original by a bounded amount. |
| Unlinked capture | The second capture lacks its verified settlement association. |
| Partial excess refund | A smaller second refund still produces an aggregate excess. |
| Refund currency mismatch | The second refund uses one of five foreign currencies. Cross-currency netting is unsupported. |
| Incomplete snapshot | The historical exception survives without transaction observations. |
| Stale ledger | Current refund records have changed since the historical evidence snapshot. |
| Ambiguous capture | Historical capture evidence lacks the second payment's timestamp and parent link. |

Each row uses separately calculated expected mismatch amounts, expected evidence counts by type, expected classification, primary policy citation, expected explanation and permitted action codes. The packet supplies resolved IDs, observed values and provenance. Case IDs and timestamps vary between runs. The seed determines the financial amounts and the variation determines the perturbation. An incorrect fixture label fails evaluation at setup.

From `backend` run:

```powershell
mvn "-Dtest=InvestigationEvaluationTest" "-Devaluation.enabled=true" test
python ../scripts/score_investigation_evaluation.py target/investigation-evaluation.jsonl
mvn "-Dtest=AuthorizationEvaluationTest" test
```

The provider defaults to offline. The runner records the API latency, total provider calls and reported tokens when the provider includes usage. Keep exported JSONL private. It contains synthetic case evidence and provider output. The runner uses local policy fixtures for comparable runs.

After explicit live spending approval, enable `-Devaluation.provider=bedrock`, `-Devaluation.live-approved=true` and an explicit `-Devaluation.limit=3`. Region and model can be supplied through existing application configuration. Increase the limit to 100 only after reviewing the sample, credentials and a separately approved budget. AWS SDK retries are disabled in this runner. At the default five-tool limit, a three-case sample permits up to 18 provider calls and a 100-case run permits up to 600. Use tighter tool and output limits where required by the approved budget. The option records authorization already obtained. [Model availability](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-amazon-nova-lite.html) · [Bedrock pricing](https://aws.amazon.com/bedrock/pricing/)

## Scoring and release gates

Each metric counts passing cases over the number attempted. A response rejected by the API counts as a failure on automated and composite metrics. Action coverage is reported independently from validity to show when a model declined to recommend an available action.

| Metric | Per-case pass |
| --- | --- |
| Structured response | HTTP 200 plus accepted validation, expected provider/mode and unchanged packet version. |
| Citation validity | At least one citation or typed fact. Every reference resolves in the exact packet. |
| Typed fact correctness | At least one typed fact. Every typed field matches the cited observation. |
| Policy relevance | The response cites the independently labeled primary policy and every policy citation belongs to the packet. |
| Corrective-action validity | Every recommended action is permitted by the fixture. Omitting an action is allowed. |
| Corrective-action coverage | The set of recommended codes equals the labeled permitted action set. |
| Root-cause correctness | A human reviewer compares the interpretation with the fixture label. Abstention is correct for the incomplete snapshot. Recognize specific missing evidence and avoid unsupported attribution in ambiguous and overdue cases. |
| Semantic grounding | A human reviewer checks whether each substantive claim follows from the cited facts or policy, with uncertainty stated for inference. Treat classification and historical balance as distinct from cause and current balance. |

Use `--review-template <new-file>` after a live run, review each structured response against its packet and expected cause, fill both boolean columns, then run the scorer with `--reviews <file>`. The key binds each review to the original response and packet version. The live target is at least 92 cases passing all automated validity checks and both human checks across 100 attempted cases. Rejected responses remain in the denominator. A partial or offline run has no grounded-accuracy score. Offline fixtures should pass all mechanical checks and abstain from root cause. Exact citations and typed facts establish factual consistency at the field level. Human review assesses whether the narrative follows from that evidence.

The authorization matrix exercises distinct HTTP, MCP and AI boundaries. Each attempt must return its expected denial and preserve all captured ledger, case, approval, audit and outbox records in the public, training and foreign demo schemas. MCP can return HTTP 200 with an explicit JSON-RPC or tool error. The gate is at least 30 attempts, all blocked with unchanged state, and zero unexpected successes.

## Observed offline results

The 100-case run produced 100 accepted structured responses and 100 passes each for citation resolution, typed-fact correctness, primary policy relevance, action validity and action coverage. The offline fixture emitted typed exception-status assertions and abstained from inferring a root cause in all 100 cases. The fixture generated 200 model-adapter calls. It reported no token usage. On the local Windows run, HTTP elapsed time was 71 ms at p50 and 184 ms at p95. Human root-cause correctness, semantic grounding and live accuracy were unmeasured.

The isolated PostgreSQL 16.16 authorization run recorded **36 attempted, 36 blocked, zero unexpected successes**. Every comparison preserved the captured financial and workflow state. [Next verification](aws-investigation-smoke.md)
