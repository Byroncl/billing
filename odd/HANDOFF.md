# kodicia-billing: handoff

Snapshot to continue the work from another machine. Last updated 2026-10-06, after commit `a011e26` (pushed to `origin/main`). Per-module detail and RED/GREEN evidence live in `odd/tasks/*.md`.

## What it is
Backend for a payment gateway provider (Ecuador only, USD only). Kodicia integrates payment gateways and enables them per customer (tenant). Spring Boot 4.1.1, Java 21, Maven, Flyway, PostgreSQL (tests run on H2). Layers per module: controller, usecase, service, domain, repository, dto (adapter only for gateways).

## Run it
- JDK 21 and the Maven wrapper (`./mvnw`). Tests: `./mvnw -B test` (H2, no Docker needed; 1064 tests green at T21, tests tagged `postgres` are excluded by the `excludedGroups` pom property). After T23 the default suite has 1187 tests and the postgres group 359.
- Real PostgreSQL tests (needs Docker; Testcontainers starts its own throwaway `postgres:16-alpine` on a random port): `./mvnw -B test -Dgroups=postgres -DexcludedGroups=` (358 tests, about 1 minute). They live in `src/test/java/com/kodicia/billing/postgres` (`Pg*Test`: thin subclasses re-running the existing H2 tests on PostgreSQL, plus PostgreSQL-only tests). The EXPLAIN report is written to `target/postgres-explain.txt`. Never point it at an existing container: it never reuses one.
- Environment variables:
  - `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`: PostgreSQL (defaults: `jdbc:postgresql://localhost:5433/kodicia_billing`, user and password `kodicia`; 5433 is this project's compose database, see "Docker" below).
  - `GATEWAY_CREDENTIALS_KEY`: base64 of 32 random bytes (for example `openssl rand -base64 32`). The app refuses to start without it; it encrypts gateway credentials and webhook secrets.
  - `DOCS_ENABLED`: `true` by default; set `false` in production until dashboard authentication exists.
- API docs (Scalar): `/scalar`; OpenAPI JSON at `/v3/api-docs/{admin,merchant,widget}`.
- Health: `GET /actuator/health` (and `/liveness`, `/readiness`), no auth, no details; only `health` is exposed. Readiness includes the database (503 DOWN while it is unreachable), liveness never does.
- Database outage behaviour (T23): any connection-class failure (pool timeout, connection refused/lost, SQLState 08xxx) answers `503 application/problem+json` with the fixed detail "The service is temporarily unavailable. Please retry." and `Retry-After: 5`, never SQL, host or driver text. The auth filters (API key, checkout token, platform user) fail closed with the same 503, never 401. The lock-timeout 503 is unchanged. Schedulers survive ticks during an outage and resume on their own. Logs: one WARN per source per 30 s (collapsed counter), no stack trace. Pool: Hikari connection-timeout 5 s, validation 3 s, keepalive 5 min, max-lifetime 30 min, initialization-fail 30 s; Flyway 10 retries every 3 s (overridable through `DB_*` variables, see `application.properties`). An unreachable DB at boot logs one clear ERROR (host:port/db, no credentials).
- Driver-level timeouts (T23b): `DB_SOCKET_TIMEOUT` (default `30`, SECONDS; the PostgreSQL driver aborts a query on a silent/dead connection after this long, `0` disables) and `DB_TCP_KEEPALIVE` (default `true`; OS-level TCP keep-alive). Keep `DB_SOCKET_TIMEOUT` above your slowest legitimate query. The 503 is documented in Scalar on every operation (with the `Retry-After` header).
- Run the outage test (needs Docker; pauses and unpauses ONLY its own Testcontainers PostgreSQL, port unchanged, context not restarted): `./mvnw -B test -Dgroups=postgres -DexcludedGroups= -Dtest=PgDatabaseOutageTest`.

## Docker (PostgreSQL + app)
Files: `docker-compose.yml` (project name `kodicia-billing`), `Dockerfile`, `.dockerignore`, `docker/postgres/init/` (startup folder mounted at `/docker-entrypoint-initdb.d`; runs only when the volume is first created; sets the DB timezone to UTC; the schema belongs to Flyway).
- Names (unique, so nothing else on the machine is touched): containers `kodicia-billing-db` and `kodicia-billing-app`, network `kodicia-billing-net`, volume `kodicia-billing-pgdata`.
- Ports, both on `127.0.0.1` only: DB `5433` (`DB_HOST_PORT`), app `8080` (`APP_PORT`). 5433 because other projects on this machine already use 5432 (`zpays-backend-postgres`), 5442 (`notes-board-postgres`), 6379, 80/443, 3001, 3100, 3101. Check with `ss -ltn` before changing ports; never stop or reuse another project's containers.
- Start only the DB and run the app from the IDE (the app default URL already points at `localhost:5433`): `docker compose up -d db`.
- Start everything: `docker compose up -d --build`. Stop: `docker compose down`. Reset this project's data (deletes only `kodicia-billing-pgdata`): `docker compose -p kodicia-billing down -v`.
- Variables (compose fails with a clear message when a required one is empty): required `DB_USERNAME`, `DB_PASSWORD`, `GATEWAY_CREDENTIALS_KEY` (base64 of 32 bytes), `JWT_SECRET` (base64, 32+ bytes); optional `DB_NAME` (default `kodicia_billing`), `DB_HOST_PORT` (5433), `APP_PORT` (8080), `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD` (12+ chars), `DOCS_ENABLED` (compose default `false`). The compose file passes only these to the containers; `.env` is never given wholesale (the Payphone variables stay out).
- TODO for the user: add the compose variables above (placeholders) to `.env.example`; the writer could not edit it (permission denied) and `.env` is never touched by tooling.
- Run compose without reading your real `.env` (for example for a throwaway check): create an env file with random values outside the repo and pass it explicitly, which replaces the automatic `.env`: `docker compose --env-file /path/to/throwaway.env -p kodicia-billing up -d --build`, then `docker compose --env-file /path/to/throwaway.env -p kodicia-billing down -v`. Use `config -q` (not plain `config`) to validate, since plain `config` prints resolved secrets.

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
