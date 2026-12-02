# LedgerPulse v2.0.0 architecture

LedgerPulse is a React investigation studio backed by one Java 21 Spring Boot application. The application reconciles workspace ledgers, stores the evidence behind cases, simulates and verifies financial corrections, and publishes their activity asynchronously.

```mermaid
flowchart LR
    Browser["React studio and Operations"]
    Vercel["Vercel Hobby<br/>Static site and same-origin Node proxy"]
    Render["Render Free<br/>NGINX gateway and Spring Boot"]
    DB[("Neon PostgreSQL<br/>Tenant ledgers, cases, approvals, sessions, audit and outbox")]

    Browser -->|"HTTPS + session / CSRF"| Vercel
    Vercel -->|"HTTPS + server-side credential"| Render
    Render -->|"TLS + workspace schema"| DB

    subgraph Application["Spring Boot application"]
        Reconcile["CSV import and reconciliation worker"]
        Cases["Case inbox, evidence graph and replay"]
        Resolve["Simulation, approval and verified posting"]
        AI["Spring AI and case-scoped MCP tools"]
        Export["Verified report export"]
    end

    Render --- Reconcile
    Reconcile -->|"Results and evidence"| Cases
    Cases --> Resolve
    Resolve -->|"Postings, audit and outbox commit together"| DB
    Cases --> AI
    Resolve --> Export
    DB -.->|"Outbox publisher, public broker disabled"| Kafka["Kafka"]
    Kafka -.->|"Idempotent activity consumer"| DB
    AI --> Fixture["Offline AI and synthetic policy fixtures"]
    AI -.-> Bedrock["Amazon Bedrock Converse"]
    AI -.->|"Read versioned policy"| S3[("Private S3")]
    Export --> Local["Local reports, ephemeral on Render"]
    Export -.->|"Upload versioned report"| S3
    S3 -.->|"Report-created event"| Lambda["AWS Lambda checksum handler"]
    Lambda -.->|"Manifest in separate S3 prefix"| S3
```

Dashed paths are disabled or opt-in on the public deployment. The Kafka flow was verified locally. The AWS adapters and handler have offline test coverage. Live Bedrock, S3 and Lambda verification remains pending.

## Ledgers, cases and corrections

- **Import and reconciliation.** CSV imports validate and stage records before atomic ledger promotion. The durable PostgreSQL worker runs deterministic, scoped rules and records the run configuration. Results, case creation and run completion commit together. Synthetic scenarios run through the same engine in isolated workspaces. [Rules](reconciliation-rules.md) · [Import staging](import-staging-and-idempotency.md) · [Worker recovery](reliability-and-recovery.md)
- **Evidence and replay.** Exceptions create workspace-scoped cases. Stable evidence IDs connect the historical snapshots, bounded transaction graph, paginated timeline and validated AI citations. The React Flow canvas, evidence inspector and replay share selection. Replay distinguishes stored observations, audit activity and derived findings. Ledger replacements preserve the original case evidence. [Investigation API](investigation-api.md)
- **Resolution.** Exact-decimal simulation binds the proposal to its rule configuration, case evidence and ledger revision. An independent reviewer approves it. Execution locks the relevant resources, rejects stale or duplicate effects and posts signed reversals against immutable source row IDs. Reconciliation of the effective ledger verifies supported corrections before commit. A manager waiver records administrative closure without a financial posting. [Resolution API](investigation-api.md#resolution-simulation-and-execution)
- **Delivery and activity.** Verified postings, case and request transitions, audit and the outbox row commit together. The publisher holds a row lock through broker acknowledgement. The consumer checks the originating workspace and atomically stores a delivery receipt and activity projection. Replayed messages cannot create new financial postings. [Outbox and replay](kafka-outbox.md)

## Identity, AI and storage

Spring Security resolves the workspace from the authenticated principal. Each workspace has its own PostgreSQL schema. The global catalog and admission lock control demo creation and reclamation. CSRF applies to writes, remembered named devices are revocable and financial approvals require the authorized role and separate reviewer. [Security and public limits](security.md)

Spring AI’s offline fixture provider and Bedrock Converse share bounded, case-scoped tools. The optional MCP endpoint uses the Java SDK and stateless Streamable HTTP with the authenticated session and URL-bound case. The application validates structured output against the versioned evidence packet. Policy retrieval ranks synthetic policy passages from local fixtures or private, versioned S3. Verified report export uses local storage or S3. The optional S3-triggered Lambda writes one checksum manifest per source version under a separate prefix. [AI and MCP](ai-investigation-integration.md) · [Policy and reports](policy-rag-and-reports.md)

## Deployment and verification

Vercel serves the static React build and forwards allowed API traffic over HTTPS to Render with a server-side gateway credential. NGINX blocks direct API requests without that credential, and Spring Boot binds to loopback inside the container. Render Free can sleep and loses local reports on restart. The public profile uses offline AI and disables hosted Kafka. The public quotas are two personal analyst workspaces and three guest slots. Email addresses are unverified and email recovery is unavailable. [Deployment and rollback](deployment.md)

Local development uses Java 21, Node 22 and PostgreSQL, with Docker Compose for reproducible packaging. GitHub Actions runs backend, frontend and PostgreSQL checks, and the Linux release workflow exercises the production images under resource limits and scans them with Trivy. Actuator, Micrometer and structured logs expose operational telemetry. [Benchmarks](performance-analysis.md) · [Authorization and AI evaluation](investigation-evaluation.md) · [Release progress](PROGRESS.md)
