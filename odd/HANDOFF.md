# kodicia-billing: handoff

Snapshot to continue the work from another machine. Last updated 2026-10-06, after commit `a011e26` (pushed to `origin/main`). Per-module detail and RED/GREEN evidence live in `odd/tasks/*.md`.

## What it is
Backend for a payment gateway provider (Ecuador only, USD only). Kodicia integrates payment gateways and enables them per customer (tenant). Spring Boot 4.1.1, Java 21, Maven, Flyway, PostgreSQL (tests run on H2). Layers per module: controller, usecase, service, domain, repository, dto (adapter only for gateways).

## Run it
- JDK 21 and the Maven wrapper (`./mvnw`). Tests: `./mvnw -B test` (H2, no Docker needed; 1064 tests green at T21, tests tagged `postgres` are excluded by the `excludedGroups` pom property).
- Real PostgreSQL tests (needs Docker; Testcontainers starts its own throwaway `postgres:16-alpine` on a random port): `./mvnw -B test -Dgroups=postgres -DexcludedGroups=` (358 tests, about 1 minute). They live in `src/test/java/com/kodicia/billing/postgres` (`Pg*Test`: thin subclasses re-running the existing H2 tests on PostgreSQL, plus PostgreSQL-only tests). The EXPLAIN report is written to `target/postgres-explain.txt`. Never point it at an existing container: it never reuses one.
- Environment variables:
  - `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`: PostgreSQL (defaults: `jdbc:postgresql://localhost:5432/kodicia_billing`, user and password `kodicia`).
  - `GATEWAY_CREDENTIALS_KEY`: base64 of 32 random bytes (for example `openssl rand -base64 32`). The app refuses to start without it; it encrypts gateway credentials and webhook secrets.
  - `DOCS_ENABLED`: `true` by default; set `false` in production until dashboard authentication exists.
- API docs (Scalar): `/scalar`; OpenAPI JSON at `/v3/api-docs/{admin,merchant,widget}`.

## Done
| Area | Notes |
|---|---|
| tenants, users | CRUD-style endpoints without deletion; disabling is a flag; passwords BCrypt |
| apikeys | scopes (`transactions:create`, ...), secret shown once and stored as SHA-256, editable `allowedIps` (IPv4/IPv6/CIDR) |
| gateways | global catalog plus per-tenant enablement; credentials AES-GCM encrypted, never returned |
| configurations | per-tenant settings (webhook URL, `allowedOrigins`) and USD limits (max per transaction, monthly count, monthly amount); Ecuador calendar month |
| auth | merchant API (`/api/v1/merchant/**`) with `X-API-Key`; widget API (`/api/v1/checkout/**`) with `X-Checkout-Token` and per-tenant Origin check |
| transactions | checkout sessions, pay, limits enforcement, free `metadata` JSON |
| outbox | charges queued in PostgreSQL with retries, stale-lock recovery and a reconciler for stuck PENDING transactions |
| webhooks | signed with HMAC-SHA256 per tenant, one-time secret reveal, SSRF guard, delivery pinned to the validated IP |
| docs | springdoc 3.1.1 plus scalar-webmvc 0.6.78 |

## Decisions that are not obvious from the code
- Checkout-session flow (Stripe style): the tenant's backend creates a session with its secret API key and receives a one-time token; the browser widget only ever holds that token, so the secret key never reaches a browser.
- Transactional outbox in PostgreSQL instead of Redis, so charges survive a backend crash. Redis only if volume ever demands it.
- `allowedIps` is for server-to-server calls. The browser widget is controlled by `allowedOrigins`; the CDN IP is irrelevant because the CDN only serves the JS file.
- The pay endpoint always answers `PENDING`; the final result is applied by the outbox worker and delivered to the tenant by webhook.
- The user integrates the real payment gateways himself: only the `PaymentGatewayAdapter` interface exists, no implementation.
- `externalId` is not unique (a failed payment can be retried with a new session). There is no idempotency key yet.

## Pending (priority order)
1. **Dashboard authentication.** All admin endpoints and the admin docs are open. Needs a decision on how Kodicia staff log in (suggestion: a separate platform-users table, because `users` belongs to tenants).
2. **Verify against real PostgreSQL.** Everything was tested on H2 only: the JSON `metadata` column, `FOR UPDATE SKIP LOCKED` parallelism in the outbox (on H2 a second worker gets an empty batch), and a real TLS webhook delivery (the TLS connector has no test).
3. **Idempotency on session creation.**
4. **Locking of the monthly limits.** Two simultaneous payments from different sessions can exceed a limit for an instant.
5. **Real gateway adapters** (the user does these).
6. **Widget**, built last: vanilla TypeScript web component served from a CDN, in a sibling folder of this repo; it holds only the checkout token and can rely on the tenant's webhook for the final result. Consider an iframe or gateway hosted fields once card data is involved.

## Working rules used so far
- Test-first (observe RED before implementation), one feature document per task in `odd/tasks/`.
- Conventional commits split by work unit, no AI attribution.
- Production hardening still needed: behind a proxy set `server.forward-headers-strategy` so `allowedIps` sees the real client address.
