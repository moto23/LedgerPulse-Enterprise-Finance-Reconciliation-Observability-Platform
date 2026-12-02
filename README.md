# LedgerPulse v2.0.0

[Live demo](https://ledgerpulse-v2.vercel.app) · [Release notes](https://github.com/moto23/LedgerPulse-Enterprise-Finance-Reconciliation-Observability-Platform/releases/tag/v2.0.0) · [Architecture](docs/ARCHITECTURE.md) · [Run locally](#run-locally)

LedgerPulse is a financial investigation and controlled resolution studio. It reconciles order, payment, refund and settlement ledgers, turns exceptions into evidence-backed cases, and lets analysts replay transactions and simulate a correction before independent approval. Operations provides CSV imports, reconciliation runs, exception review and audit history.

## Verified engineering results

| Check | Observed result |
| --- | --- |
| Reconciliation scale | **100,000 orders / 96,000 payments** produced **101,000 results in 88.063 s** of server execution on isolated PostgreSQL 16.16. [Benchmark and artifacts](docs/performance-analysis.md#phase-4a1-benchmark-ladder) |
| Execution improvement | **83.16% less server execution time**, from **221.815 s to 37.349 s**, after indexing settlements by payment ID in the paired 50,000-order / 48,000-payment run. Persisted results were identical. [Method and timings](docs/performance-analysis.md#phase-4a1-benchmark-ladder) |
| Kafka replay | **10,000 real deliveries**, **9,990 duplicates ignored** and **zero additional financial postings**. [Replay setup](docs/kafka-outbox.md) |
| Authorization | **36 of 36 unauthorized attempts blocked**. [Authorization matrix](docs/investigation-evaluation.md) |
| Controlled recovery | A ready standby marked the interrupted run failed in **1.055 s**. The attempt committed zero results and the ledger was unchanged. A separate local cold launch reached readiness in **29.929 s**. [Recovery experiment](docs/reliability-and-recovery.md#measured-recovery-on-isolated-postgresql) |

The scale and tuning figures are single samples on the same Windows laptop. The recovery times describe isolated experiments. All 100 offline AI cases passed mechanical checks. Live model accuracy has yet to be measured.

## Investigation workspace

![Public showcase with the three synthetic investigation scenarios](docs/design/phase-3c-4/landing-1440.png)

![Investigation studio with transaction graph, original evidence and replay timeline](docs/design/post-deployment/hosted-case-graph-1440.png)

![Resolution Sandbox showing the projected financial effect and supporting evidence](docs/design/phase-3c-4/sandbox-1440.png)

## Try the three scenarios

Launch a guest demo to open a scenario in an isolated analyst workspace. Follow the case from the transaction canvas and chronological replay to its AI brief and resolution simulation. Financial execution requires an independently approved proposal in an authorized training workspace.

| Scenario | What you investigate |
| --- | --- |
| Duplicate capture | Trace two captures to one order and simulate reversing the extra capture and its linked settlement. |
| Excess refund | Inspect refunds that exceed the original capture and simulate reversing the extra refund. |
| Overdue settlement | Identify missing or late settlement evidence. An authorized manager can record an administrative waiver. A waiver leaves the financial discrepancy open. |

## Reconciliation classifications

The engine assigns the first applicable order-level result in the order below, then scans separately for orphan payments.

| Classification | Meaning |
| --- | --- |
| UNMATCHED_ORDER | An order has no provider payment. |
| DUPLICATE_PAYMENT | More than one payment references the same order. |
| REFUND_MISMATCH | The refund exceeds the permitted amount, uses a different currency, or references an unknown or inconsistent order or payment. |
| AMOUNT_MISMATCH | Payment amount or currency differs from the order. |
| SETTLEMENT_DELAYED | Settlement is overdue or arrived after the configured deadline. |
| MATCHED | No discrepancy was detected under the run’s scope and rules. |
| ORPHAN_PAYMENT | A provider payment references an order absent from the ledger. |

[Rule ordering and triggers](docs/reconciliation-rules.md) · [Investigation and resolution API](docs/investigation-api.md)

## Stack and deployment

| Verification | Implemented stack |
| --- | --- |
| Publicly hosted | React, TypeScript, Vite, React Flow, Motion and Lucide on Vercel Hobby. A same-origin Node.js API proxy forwards to unprivileged NGINX and Java 21 on Render Free. Spring Boot, Spring Security, Spring Data JPA/Hibernate and Flyway use Neon PostgreSQL over TLS. |
| Locally verified | Apache Kafka and Spring Kafka, Spring AI with a deterministic fixture provider, Java MCP SDK, local report storage, OpenAPI/Swagger, Actuator, Micrometer and Prometheus-format metrics. Maven, Python scripts, Docker Compose and GitHub Actions support builds and verification with JUnit 5, MockMvc, jqwik, Testcontainers, Playwright and Trivy. |
| Implemented, live verification pending | Amazon Bedrock Converse, private versioned Amazon S3 and the S3-triggered AWS Lambda report checksum handler packaged with AWS SAM. |

The static landing page stays available while the Render backend sleeps. A cold start can delay the first interactive request. The public profile has **two personal analyst workspaces** and **three guest slots**. Emails are unverified, email recovery is unavailable and remembered devices last up to 30 days. Public AI uses offline fixtures, hosted Kafka is disabled and report files are ephemeral. The public demo uses synthetic data. [Deployment and rollback](docs/deployment.md) · [Security model](docs/security.md)

## Run locally

Configure a local operator or enable isolated demo access first. [Authentication setup](docs/security.md#local-configuration-and-hosting)

```bash
docker compose up --build
```

The frontend listens on port 5173, the API on 8080 and Swagger UI at `/swagger-ui.html`. With local credentials in `LEDGERPULSE_USERNAME` and `LEDGERPULSE_PASSWORD`, generate and benchmark synthetic data against an isolated database.

```bash
python scripts/generate_sample_data.py --output sample-data --orders 50000 --payments 48000
python scripts/benchmark_demo.py --data-dir sample-data
```

Run backend tests with `mvn test` in `backend`, and build the frontend with `npm ci` and `npm run build` in `frontend`. [Benchmark reproduction](docs/performance-analysis.md) · [API contracts](docs/investigation-api.md) · [Recovery procedures](docs/reliability-and-recovery.md)
