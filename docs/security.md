# Authentication and workspace API

LedgerPulse uses Spring Security sessions. Named accounts come from server configuration and use BCrypt hashes. The server sets an opaque, HTTP-only session cookie and rotates the session ID on sign-in and demo creation. Sessions expire after 30 minutes of inactivity. Demo access also expires two hours after creation. The browser obtains a session-bound CSRF token from the API and sends it on each write. LedgerPulse derives audit actors from the authenticated principal.

## Roles

| Operation | Analyst | Manager |
| --- | --- | --- |
| Read the workspace ledger summary, imports, run status, exceptions and history | Yes | Yes |
| Import CSVs, start or cancel runs, investigate open exceptions, export CSV | Yes | Yes |
| Waive, reopen or edit a closed exception | 403 | Yes |
| Simulate and submit a proposal, cancel one's own pending or approved request | Yes | Yes |
| Approve or reject another user's submission and execute an approved request | 403 | Yes |
| Read audit logs and operational metrics | 403 | Yes |

Named users share the original operator workspace. Each demo gets an empty schema, an analyst session and an opaque identity. A foreign run, import job or exception ID receives the same 404 as an unknown ID. Failed or missing credentials and expired sessions receive 401 on protected reads. A missing or invalid CSRF token on a write receives 403.

## Private synthetic training

On a private training instance, set `--app.security.private-training=true` and configure two distinct named accounts. Both sessions route to the migrated `synthetic_training` schema, and the scheduler processes its runs. The normal operator ledger remains in `public`. The switch defaults to false and applies to every named session on that instance. Separate human operators sign in and perform submission and review. Each resolution event records its authenticated actor. Direct exception edits cannot financially verify a case.

A public demo remains an isolated analyst session. Visitors can simulate and submit. A future two-person public demo could issue a single-use, expiring invitation for a separately authenticated reviewer, bound to that demo and request. Shared manager credentials and self-granted role switches would defeat independent review.

## Frontend contract

| Request | Response |
| --- | --- |
| `GET /api/auth/csrf` | 200 with `{headerName, token}`. Keep the session cookie and use the returned header on writes. |
| `POST /api/auth/login` | Send form-encoded `username` and `password` with CSRF. Success returns 204. Invalid credentials return 401. |
| `POST /api/auth/demo` | With CSRF and a new anonymous session, returns 201 and the current-user document. An existing demo returns 200 and the same workspace. A signed-in named user receives 409. A disabled demo returns 503 and capacity exhaustion or provisioning contention returns 429. |
| `GET /api/auth/me` | 200 with `{username, role, workspaceId, demo, expiresAt}` for a valid session. `expiresAt` is the demo's absolute expiry or null. |
| `POST /api/auth/logout` | With CSRF, clears the server session and returns 204. |

- **Named workflow** — Fetch CSRF, sign in, fetch the current user and a new CSRF token. Load the workspace dashboard and show controls for the current role. Managers can finalize exceptions and inspect audit logs.
- **Demo workflow** — Fetch CSRF, create a demo, and fetch a new CSRF token. The visitor can upload synthetic CSV files, start reconciliation, poll by run ID and inspect exceptions. Logout or expiry ends access. A new demo starts with its own empty ledger.

Existing finance URLs and payloads remain usable with an authenticated session. Refresh CSRF after session changes. The current React entry screen provides these flows with the existing operations UI. The Python import and benchmark clients use the same protocol with `LEDGERPULSE_USERNAME` and `LEDGERPULSE_PASSWORD`.

## Local configuration and hosting

- Set `APP_SECURITY_ANALYST_USERNAME` and `APP_SECURITY_ANALYST_PASSWORD_HASH` for analyst access. Set the corresponding `APP_SECURITY_MANAGER_USERNAME` and `APP_SECURITY_MANAGER_PASSWORD_HASH` for manager access. Use distinct usernames and BCrypt costs 10–16. For example, run `htpasswd -nBC 12 analyst` interactively and use the hash after the username separator. Supply hashes through server configuration. An omitted pair disables that account. In Compose, use a single-quoted value for a hash stored in an untracked `.env` file.
- Set `APP_SECURITY_DEMO_CAPACITY` to a small positive count to enable demos. The count bounds retained demo schemas, including expired ones. Expiry revokes access. Retention cleanup is an operator task during downtime. Remove only expired demo schemas and their catalog entries after confirming the target database and schema IDs. The database role needs schema creation privileges when demos are enabled.
- For Vercel and a separately hosted backend, serve `/api/*` through the frontend origin using an HTTPS reverse proxy. Set `VITE_API_BASE_URL` to an empty string for relative requests, `APP_SESSION_COOKIE_SECURE=true` on the backend, and `APP_CORS_ALLOWED_ORIGINS` to the exact frontend origin. Verify the proxy preserves `Set-Cookie`, credentials, and CSRF request headers. The host-only `SameSite=Lax` cookie supports this topology. Unrelated frontend and backend sites would require cross-site cookies subject to browser policy. Use the same hostname for the frontend and API in localhost development. In-memory sessions require a single backend instance or a shared session store before horizontal rollout. [Spring Security CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html) · [Vercel external rewrites](https://vercel.com/docs/routing/rewrites)
- Before public hosting, verify patch support for the deployed Spring Boot line, configure HTTPS and rate limits for login and demo admission, and set demo retention and traffic limits. Authenticated AI and MCP requests use the same session and workspace rules. Live Bedrock deployments also need an explicit request quota. [AI and MCP boundaries](ai-investigation-integration.md)

## Public deployment

The live Vercel and Render release passed HTTPS session, CSRF, cross-workspace denial, rate-limit and cache-control checks. Render protects API access with a server-side gateway credential. Spring listens on loopback, and public management exposure is limited to gateway health. [Deployment runbook](deployment.md#live-deployment) · [Hosted verification](PROGRESS.md#hosted-release-verification--2-december-2026)

1. Run one Spring instance with `SPRING_PROFILES_ACTIVE=public`. Set `PUBLIC_HTTPS_ORIGIN` to the exact frontend origin. Inject `PUBLIC_DATABASE_JDBC_URL` (hosted PostgreSQL with certificate and hostname verification), `PUBLIC_DATABASE_USER` and `PUBLIC_DATABASE_PASSWORD` through the host secret store. Use a dedicated database and non-superuser role with migration and workspace-schema creation rights. Keep named operator and manager logins unset on the public instance. Configure a small positive `APP_SECURITY_DEMO_CAPACITY` after checking storage capacity.
2. Expose the frontend gateway through one HTTPS origin with HTTP redirection and HSTS at the TLS terminator. Only the gateway should reach the backend. The frontend image serves the built Vite files and forwards `/api/` to the private service named `backend` on port 8080. For separately hosted static files, set `VITE_API_BASE_URL` to an empty string at build time and enforce equivalent limits on **every** path to the API, including the provider origin. Verify cookies, CSRF and deep links across the actual proxy. Compose is a loopback development topology with development database credentials.
3. The gateway limits login and demo admission to six requests per minute per socket peer with a burst of four. Admission and CSRF share a 60/minute server budget with a burst of twelve. Other API routes have per-peer read/write limits. Behind another proxy the socket is shared. Apply client-specific limits at the trusted ingress or configure real-IP handling only for known proxy addresses. Public multipart uploads are limited to 2 MB per file and 3 MB per request. Size backend memory, disk, database connections and host concurrency for the approved traffic.
4. Public mode selects offline AI, local reports, one concurrent investigation, secure session cookies, health-only management exposure and disabled API docs, MCP, Kafka and private training. Remove conflicting higher-precedence settings and AWS credentials from the deployment. Mount the report directory privately, writable by backend UID 10001, on storage supporting hard links. Record whether retention survives redeploy. Public analysts cannot generate a verified correction alone. Test report export with two distinct accounts on the separate private training deployment.
5. Demo expiry denies access after two hours. Expired schemas still count towards capacity. Schedule downtime for cleanup, verify the exact expired `demo_<hex>` schema and catalog entry, delete those together transactionally, and apply the same retention policy to its private artifacts. Protect `public`, `synthetic_training`, and all active schemas. Monitor capacity and test rollback before public traffic.

## Dependency and security review · 2 December 2026

The initial local HTTPS smoke inherited a debug setting and Spring MVC logged serialized CSRF response fields. The public profile now sets web, SQL and security logger levels explicitly. The CSRF response also redacts its token from diagnostic text in all profiles. A repeat HTTPS smoke with debug enabled found zero CSRF response dumps and zero Hibernate SQL debug lines. The browser still received its token and a Secure, HttpOnly, SameSite=Lax cookie.

| Surface | Finding and disposition |
| --- | --- |
| Frontend | The original image ran Vite 8.0.16 on all interfaces. This met the exposure condition in the critical dev-server advisory. Updated to Vite 8.1.7, patched the flagged PostCSS, Nano ID and source-map-js dependencies, restricted native dev/preview binding and replaced the image runtime with unprivileged static NGINX. npm audit went from four high package findings to zero. [Vite advisory](https://github.com/vitejs/vite/security/advisories/GHSA-p4f5-76q4-ffq7) |
| Java runtime | Updated the Tomcat 10.1 line to 10.1.62, Jackson BOM to 2.21.7, PostgreSQL JDBC to 42.7.12 and Commons Lang to 3.18.0. Checked Apache's newer release advisories independently of OSV. Tomcat clustering, container FORM authentication and TLS-PSK are unused. [Apache advisories](https://tomcat.apache.org/security-10.html) |
| Residual Maven matches | OSV flagged 17 of 179 original runtime coordinates. The final inventory has 12 flagged coordinates and 29 distinct IDs. Four Netty modules and three HttpComponents modules include client, codec and HTTP/2 advisories. Public HTTP terminates at the gateway and embedded Tomcat. Review outbound paths before enabling AWS. Kafka compression dependencies LZ4 and Snappy are present with the broker disabled. Log4j API has a MapMessage JSON encoding advisory. No such production logging path was identified. Reassess these artifacts at each release. |
| Spring and MCP | The custom security chain uses string matchers and denies unmatched requests. The Boot path-normalization advisory concerns `EndpointRequest` and `PathRequest`. The flagged Spring MVC features are XSLT views and SSE fragment rendering. The app uses JSON MVC controllers. The MCP SDK has a DNS-rebinding advisory and public mode disables its transport. Record the Spring Boot 3.5 patch-support decision before exposure. [Boot advisory and patch availability](https://spring.io/security/cve-2026-59414/) · [MCP advisory](https://osv.dev/vulnerability/GHSA-8jxr-pr72-r468) |
| AI and finance | Model evidence is untrusted. The app checks each proposed tool name and empty arguments before dispatch, validates citations and typed facts and binds tools to the authenticated case. An interpretation still requires analyst judgment. Recheck the Spring AI resolver and Bedrock media advisories before live usage. Submission, independent review, version checks, execution locks, verified results and outbox writes remain server-side. An administrative waiver has a distinct outcome. [Tool resolver advisory](https://spring.io/security/cve-2026-59318/) · [Bedrock media advisory](https://spring.io/security/cve-2026-59336/) |
| Secrets and supply chain | A filename-only scan of the non-ignored workspace found no private-key headers or recognizable AWS access-key IDs or GitHub tokens in the checked formats. Historical commits, external secret stores and opaque tokens require separate coverage. Local dotenv and AWS files are ignored. The frontend image excludes dotenv and npm credentials from its context. CI pins action commits, uses read-only repository contents access and disables checkout credential persistence. Build/runtime base images are pinned by registry digest. Refresh digests and scan built OS images during release. |

Reproduce the inventory from `backend` with `mvn dependency:list -DincludeScope=runtime -DoutputFile=target/runtime.txt`. From the repository root run `python scripts/audit_maven_runtime.py backend/target/runtime.txt`. The script sends public artifact names and versions to OSV. Review each advisory's affected feature against the deployment profile. From `frontend` run `npm ci`, `npm audit --registry=https://registry.npmjs.org` and `npm run build` with Node 22.23.5. Both databases of advisories change over time.
