# AI investigation and MCP

## API

`POST /api/cases/{id}/ai-investigation` uses the current session and CSRF token. It takes the case ID from the URL. A successful response has `provider`, `model`, `simulated`, `packetVersion`, `validation` and `investigation`. The investigation uses the Phase 2F.1 advisory contract. `provider=offline` and `simulated=true` identify deterministic fixtures. The provider and packet version come from the server.

| HTTP status | Meaning |
| --- | --- |
| 200 | Structured investigation passed validation. |
| 401 / 403 / 404 | Session or CSRF failure, or unavailable case in the caller's workspace. |
| 422 | Malformed structured output, invalid tool call, tool budget exhaustion, stale packet or failed evidence validation. The response with validation details has no investigation. |
| 429 | The configured concurrent investigation slots are busy. |
| 502 / 503 / 504 | Provider failure, disabled or interrupted investigation, or request timeout. |

The backend supplies a bounded authorized packet and a JSON Schema generated from `InvestigationResponse`. Spring AI runs tool calls through a request-local allowlist. All six tools accept empty arguments and use the server-bound case ID. The backend validates the final output against a refreshed authorized packet. It checks citation membership, exact typed facts, policy IDs and supported corrective action codes. Narrative interpretations still require semantic review. Evidence strings and tool responses are data and can contain untrusted text.

## Provider configuration

Java 21 and Maven 3.9.11 are unchanged. Spring Boot 3.5.15 aligns with Spring AI 1.1.8. The Boot parent manages Spring Security and the underlying Boot stack. springdoc 2.10.1 supports Boot 3.5. The application uses the Spring AI Bedrock Converse model module directly to construct bounded AWS clients only in live mode. [Spring AI 1.1.8 release](https://github.com/spring-projects/spring-ai/releases/tag/v1.1.8) · [springdoc compatibility](https://springdoc.org/v2/faq.html#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot)

| Setting | Default |
| --- | --- |
| `LEDGERPULSE_AI_MODE` | `disabled`. Set `offline` for deterministic tests or `bedrock` for explicitly authorized live usage. |
| `app.investigation-ai.region` | `us-east-1` |
| `app.investigation-ai.model` | `amazon.nova-lite-v1:0`, a low-cost tool-capable model with in-region Converse access in N. Virginia. |
| `app.investigation-ai.temperature` | 0.1 |
| `app.investigation-ai.max-output-tokens` | 1,200 per Converse reply |
| `app.investigation-ai.max-tool-calls` | 5 total. The backend checks each round before executing tools. |
| `app.investigation-ai.request-timeout` | 20 seconds end to end. The AWS client also bounds each call. |
| `app.investigation-ai.retries` | One AWS SDK retry per Converse request, with a maximum configurable value of two. |
| `app.investigation-ai.concurrent-requests` | Two active requests per instance with immediate rejection at capacity. |
| `LEDGERPULSE_MCP_ENABLED` | `false`. Enables the case-scoped MCP endpoint independently from the model. |

Set the dotted properties with Spring command-line arguments or `SPRING_APPLICATION_JSON`. Bedrock uses the AWS SDK default credential chain. Live testing requires an approved spend limit, a valid credential source, regional model access and `bedrock:InvokeModel` scoped to the configured model or inference profile. Keep live mode on a controlled synthetic environment with a request quota before wider access. [Nova Lite model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-amazon-nova-lite.html) · [Converse permissions](https://docs.aws.amazon.com/bedrock/latest/userguide/conversation-inference.html) · [Bedrock pricing](https://aws.amazon.com/bedrock/pricing/)

## MCP transport

The official MCP Java SDK 0.18.3 exposes stateless Streamable HTTP in the existing Spring MVC process at `POST /api/cases/{id}/mcp`. A client supplies the session cookie, CSRF header and `Accept: application/json, text/event-stream`. It can initialize, list tools and invoke an allowed tool with `arguments: {}`. The caller identity comes from Spring Security on each request and the case from its URL. Foreign or expired workspace access fails. The MCP capabilities consist of `getCaseEvidence`, `getTransactionHistory`, `getEventTimeline`, `getAvailableResolutionActions` `simulateResolution` and `searchResolutionPolicy`. The Spring AI provider uses native tool calling, while MCP clients use JSON-RPC over HTTP with the same authorized readers. [MCP WebMVC transport source](https://github.com/modelcontextprotocol/java-sdk/blob/v0.18.3/mcp-spring/mcp-spring-webmvc/src/main/java/io/modelcontextprotocol/server/transport/WebMvcStatelessServerTransport.java)

Run `mvn "-Dtest=InvestigationAiIntegrationTest,InvestigationFoundationTest,BedrockInvestigationConfigurationTest" test` from `backend` for the offline contract and MCP checks. The Bedrock configuration test constructs a real client and model without invoking AWS. Local PostgreSQL verification uses an isolated database. Live output quality requires a separately authorized evaluation.
