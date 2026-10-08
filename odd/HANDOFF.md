# kodicia-billing: handoff

Snapshot to continue the work from another machine. Last updated 2026-10-07, after T29. Per-module detail and RED/GREEN evidence live in `odd/tasks/*.md`.

## Contents
1. What it is
2. Run it and test it
3. Environment variables and properties
4. Docker (PostgreSQL + app)
5. Public key pair
6. Idempotency
7. Payphone integration and the live smoke test
8. Done
9. Decisions that are not obvious from the code
10. Pending
11. Working rules

## 1. What it is
Backend for a payment gateway provider (Ecuador only, USD only). Kodicia integrates payment gateways and enables them per customer (tenant). Spring Boot 4.1.1, Java 21, Maven, Flyway, PostgreSQL (the default suite runs on H2; a second group runs on real PostgreSQL). Layers per module: controller, usecase, service, domain, repository, dto (adapter only for gateways).

## 2. Run it and test it
- JDK 21 and the Maven wrapper (`./mvnw`).
- Default suite (H2, no Docker, tests tagged `postgres` and `payphone-live` are excluded by the `excludedGroups` pom property): `./mvnw -B test`. After T36a: 2061 tests (1828 after T29), 0 failures, 1 skipped (the opt-in live Payphone test, skipped by design).
- PostgreSQL group (needs Docker): `./mvnw -B test -Dgroups=postgres -DexcludedGroups=`. 684 tests (after T29), about 2 minutes. Testcontainers starts its OWN throwaway `postgres:16-alpine` on a random port and never reuses an existing container; it runs with `max_connections=300` because each cached Spring context keeps its own 10-connection pool. Tests live in `src/test/java/com/kodicia/billing/postgres` (`Pg*Test`: thin subclasses re-running the H2 tests on PostgreSQL, plus PostgreSQL-only tests). The EXPLAIN report is written to `target/postgres-explain.txt`. Run it as a separate step after the default suite (the forked JVM has died once or twice when started right after it: just re-run).
- Outage test (pauses and unpauses ONLY its own Testcontainers PostgreSQL): `./mvnw -B test -Dgroups=postgres -DexcludedGroups= -Dtest=PgDatabaseOutageTest`.
- API docs (Scalar): `/scalar`; OpenAPI JSON at `/v3/api-docs/{admin,merchant,widget,auth,webhooks}`.
- Health: `GET /actuator/health` (and `/liveness`, `/readiness`), no auth, no details. Since T39a the actuator lives on a SEPARATE management port (`KODICIA_MANAGEMENT_PORT`, default 8081, bound to `KODICIA_MANAGEMENT_ADDRESS`, default 127.0.0.1; compose sets 0.0.0.0 inside the container and does NOT publish it) and exposes only `health` and `prometheus`; the main port answers 404 for every `/actuator/**` path. Readiness includes the database (503 DOWN while unreachable); liveness never does.
- Database outage behaviour (T23): any connection-class failure answers `503 application/problem+json` with a fixed detail and `Retry-After: 5`, never SQL, host or driver text. The auth filters fail closed with the same 503, never 401. Schedulers survive an outage and resume by themselves. Logs: one WARN per source per 30 s. An unreachable DB at boot logs one clear ERROR (host:port/db, no credentials).

## 3. Environment variables and properties
Required to boot (the app refuses to start without them): `GATEWAY_CREDENTIALS_KEY` and `JWT_SECRET`.

| Variable | Required | Purpose and default |
|---|---|---|
| `DB_URL` | no | JDBC URL; default `jdbc:postgresql://localhost:5433/kodicia_billing` (this project's compose DB). Compose sets it for the app container. |
| `DB_USERNAME`, `DB_PASSWORD` | no for the app (default `kodicia`); YES for compose | PostgreSQL credentials. |
| `DB_NAME` | compose only | Database name, default `kodicia_billing`. |
| `DB_HOST_PORT` | compose only | Host port of the DB, default `5433` (loopback). |
| `APP_PORT` | compose only | Host port of the app, default `8080` (loopback). |
| `GATEWAY_CREDENTIALS_KEY` | YES | Base64 of 32 random bytes. Encrypts gateway credentials, webhook secrets and idempotency tokens (AES-GCM). |
| `JWT_SECRET` | YES | Base64, at least 32 bytes. Signs platform-admin access tokens (HS256, issuer `kodicia-billing`). |
| `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD` | no | First platform admin, created at startup ONLY when `platform_users` is empty and both are set (password 12+ chars, at most 72 bytes; never logged). Remove them once the admin exists. |
| `DOCS_ENABLED` | no | `true` by default in the app (compose default `false`). Turns off both the OpenAPI JSON and Scalar. |
| `KODICIA_CRYPTO_KEYS` | no | Extra encryption keys for rotation, `id:base64,id:base64` (ids `[a-z0-9]{1,8}`, never `k0`; `k0` is `GATEWAY_CREDENTIALS_KEY`). Empty = single-key deployment. See "Encryption key rotation, operator runbook (T37b)". |
| `KODICIA_CRYPTO_ACTIVE_KEY_ID` | no | The key id new secrets are encrypted under, default `k0`. Must name a configured key. |
| `KODICIA_RATELIMIT_ENABLED` | no | `true` by default. `false` switches EVERY in-memory rate limit off (see "Rate limiting (T36a)"). |
| `KODICIA_RATELIMIT_PEPPER` | no | Optional base64 secret (at least 16 bytes, e.g. `openssl rand -base64 32`) that keys the in-memory bucket hashes. NOT `JWT_SECRET`, NOT `GATEWAY_CREDENTIALS_KEY`. |
| `DB_CONNECTION_TIMEOUT_MS` | no | Hikari connection timeout, default `5000`. |
| `DB_VALIDATION_TIMEOUT_MS` | no | Hikari validation timeout, default `3000`. |
| `DB_KEEPALIVE_MS` | no | Hikari keepalive, default `300000`. |
| `DB_MAX_LIFETIME_MS` | no | Hikari max lifetime, default `1800000` (keep at or below the network idle limit). |
| `DB_INIT_FAIL_TIMEOUT_MS` | no | Wait for a slow DB at boot, default `30000`. |
| `DB_SOCKET_TIMEOUT` | no | Driver socket timeout in SECONDS, default `30`, `0` disables; keep it above your slowest legitimate query. |
| `DB_TCP_KEEPALIVE` | no | OS-level TCP keep-alive, default `true`. |
| `DB_FLYWAY_CONNECT_RETRIES`, `DB_FLYWAY_CONNECT_RETRIES_INTERVAL` | no | Flyway first-connection retries, defaults `10` and `3s`. |
| `TOKEN_PAYPHONE`, `STORE_ID_PAYPHONE` | only for the live smoke test | Read by `PayphoneLiveSmokeTest` only; never passed to the app or containers. |

Properties in `application.properties` (defaults shown; none is required):
- `kodicia.outbox.*`: `enabled=true` (switches ALL outbox schedulers, including the idempotency cleanup), `poll-interval-ms=2000`, `batch-size=20`, `max-attempts=8`, `stale-lock-minutes=5`, `reconcile-interval-ms=60000`, `reconcile-after-minutes=10`, `backoff=5s,30s,2m,10m,1h,3h,6h,12h`.
- `kodicia.webhooks.*`: `max-attempts=8`, `connect-timeout=3s`, `request-timeout=5s`, `max-response-bytes=8192`, `allow-private-addresses=false` (DEVELOPMENT ONLY, disables the SSRF guard; keep false).
- `kodicia.checkout.result-window=30m` (how long after payment the widget may still read `/session/result`; `0` disables).
- `kodicia.idempotency.*`: `ttl=24h`, `cleanup-enabled=true`, `cleanup-interval-ms=3600000`.
- `kodicia.gateways.payphone.*`: `base-url`, `link-ttl-hours=1` (1..24), `on-demand-interval=3s`, `link-hosts` (see section 7), `links-per-minute=25` and `max-queue-wait=120s` (link creation queue, see "Link creation queue (T28a)"), `status-per-minute=25` (the status-query budget, see "Status budget and provider 429 (T28b)").
- `kodicia.public-base-url` (NO default, commented out in the file): the public https address of this service, see "Payphone external notification (T29)". Must be `https` or the application refuses to start; when unset the admin view omits `notificationUrl` and says so.
- `kodicia.auth.access-token-ttl=60m` (the secret comes from `JWT_SECRET`).
- Behind a proxy set `server.forward-headers-strategy` so `allowedIps` sees the real client address.

Key generation lives OUTSIDE this repository: a separate local tool produces `JWT_SECRET` and `GATEWAY_CREDENTIALS_KEY`. Equivalent by hand: `openssl rand -base64 48` for `JWT_SECRET` and `openssl rand -base64 32` for `GATEWAY_CREDENTIALS_KEY`.

## 4. Docker (PostgreSQL + app)
Files: `docker-compose.yml` (project name `kodicia-billing`), `Dockerfile` (multi-stage: JDK 21 build, JRE 21 runtime, non-root, layered jar, no secrets baked in), `.dockerignore`, `docker/postgres/init/` (mounted at `/docker-entrypoint-initdb.d`; runs only when the volume is first created; sets the DB timezone to UTC; the schema belongs to Flyway).
- Names (unique, so nothing else on the machine is touched): containers `kodicia-billing-db` and `kodicia-billing-app`, network `kodicia-billing-net`, volume `kodicia-billing-pgdata`.
- Ports, both on `127.0.0.1` only: DB `5433` (`DB_HOST_PORT`), app `8080` (`APP_PORT`). 5433 because other projects on this machine use 5432, 5442, 6379, 80/443, 3001, 3100, 3101. Check with `ss -ltn` before changing ports; never stop or reuse another project's containers.
- Only the DB (run the app from the IDE; its default URL already points at `localhost:5433`): `docker compose up -d db`.
- Everything: `docker compose up -d --build`. Stop: `docker compose down`. Reset this project's data (deletes only `kodicia-billing-pgdata`): `docker compose -p kodicia-billing down -v`.
- Compose variables (it fails with a clear message when a required one is empty): required `DB_USERNAME`, `DB_PASSWORD`, `GATEWAY_CREDENTIALS_KEY`, `JWT_SECRET`; optional `DB_NAME`, `DB_HOST_PORT`, `APP_PORT`, `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD`, `DOCS_ENABLED`. Only these reach the containers; `.env` is never given wholesale (the Payphone variables stay out).
- `--env-file` how-to (never use the real `.env` for a verification): create an env file with random throwaway values OUTSIDE the repo and pass it explicitly, which replaces the automatic `.env`: `docker compose --env-file /path/to/throwaway.env -p kodicia-billing up -d --build`, later `docker compose --env-file /path/to/throwaway.env -p kodicia-billing down -v`. Validate with `config -q` (plain `config` prints resolved secrets).
- TODO for the user: add the compose variables (placeholders) to `.env.example`; tooling never touches `.env` or `.env.example`.

## 5. Public key pair
- Every API key has a paired public key, Stripe style: the secret key (`kod_...`, shown once, stored as SHA-256) is for the tenant's server; the public key is for the browser widget.
- Format `kod_pk_` + 24 random base64url characters (144 bits). Stored in clear, UNIQUE, returned in every API key response and in the creation response. New keys always get one: the entity factory rejects a null or blank public key (`IllegalArgumentException`, T27). Keys created before V15 may still have NULL (the column is nullable) until rotated.
- Widget calls (`/api/v1/checkout/**`) must carry BOTH headers: `X-Checkout-Token` (the one-time session token) and `X-Public-Key`. The filter requires that the key exists, is active and not expired, belongs to the session's tenant, and is the key that created the session. Any failure answers the same generic 401 as a bad token. Sessions are bound to their creating API key (`checkout_sessions.api_key_id`; the factory rejects a null key id since T27); old NULL rows are rejected by the widget. Deactivating or expiring a key kills its in-flight sessions. The CORS preflight allows `X-Public-Key`.
- Rotation (admin, platform token): `POST /api/v1/tenants/{tenantPublicId}/api-keys/{publicId}/public-key` returns the new public key (also gives the first one to a pre-V15 key); the secret and settings do not change and the old public key stops working immediately.
- Honest caveat: a public key is NOT a secret (it lives in the browser). The real protection of the widget is the one-time session token, the per-tenant `allowedOrigins`, and the secret key needed to create sessions. The pair adds: the widget identifies itself, a token cannot be used with another key's public key, and a key can be rotated without touching the secret.

## 6. Idempotency
- Optional header `Idempotency-Key` (1..128 chars of `[A-Za-z0-9_-]`, else 400) on `POST /api/v1/merchant/checkout-sessions`.
- Scope is PER API KEY (T26, migration V17): uniqueness and lookup are on `(api_key_id, idem_key)`. A replay (same key, same canonical body, not expired) returns 201 with the original body and token plus `Idempotent-Replayed: true`. Another API key of the same tenant using the same string gets its own independent session.
- Same key with a different body: 422. Same key while the first request is still in flight: 409 (the DB unique constraint arbitrates; the loser rolls back and a retry replays).
- Retention `kodicia.idempotency.ttl=24h`; the stored token is AES-GCM encrypted. Cleanup of expired keys is scheduled and only runs while `kodicia.outbox.enabled=true` (and `kodicia.idempotency.cleanup-enabled=true`).
- `externalId` is not unique (a failed payment can be retried with a new session).

## 7. Payphone integration and the live smoke test
- Gateway code `PAYPHONE` (create it in the catalog). Per-tenant credentials JSON `{"token": "...", "storeId": "..."}`, both required (400 otherwise) when enabling the gateway or replacing its credentials; stored AES-GCM encrypted.
- LINK flow: the widget `POST /api/v1/checkout/session/pay` commits the PENDING transaction (short client ref of 14 chars, session COMPLETED, VERIFY job due in about 5 s) and AFTER the commit, outside any DB transaction, the SERVER creates the Payphone link with the tenant's token. Answer `200 {transactionPublicId, status: "PENDING", action: {type: "OPEN_URL", url, expiresAt}}`. The widget opens `url` in a NEW window or tab (Payphone forbids iframes) and polls `GET /api/v1/checkout/session/result`. If Payphone fails or returns a URL outside the allowlist: transaction FAILED, `transaction.failed` webhook, VERIFY job cancelled, `502` with `Retry-After: 10` (new session needed).
- The result is learned ONLY by our server-to-server query `GET /api/Sale/client/{ref}`: by the VERIFY job (5, 5, 10, 10, 15, 15 s, then every 30 s until the link expiry plus 2 min, then EXPIRED for a link that was created and went unpaid, or FAILED / LINK_CREATION_FAILED when the link was never created) and on demand from `/session/result` while AWAITING_PAYMENT (at most one query per 3 s per transaction). `statusCode` 3 = APPROVED (gateway reference = Payphone `transactionId`), 2 = CANCELED (never DECLINED: Payphone does not tell customer cancellation from bank rejection). Errors calling Payphone never finalize a transaction.
- URL allowlist `kodicia.gateways.payphone.link-hosts=payp.page.link,pay.payphonetodoesposible.com,payphone.app,*.payphone.app` (https only; `*.x` matches subdomains only). `base-url` is application configuration, never tenant input.
- Payphone limits: 30 link creations per minute (shared per account); `clientTransactionId` max 15 chars.
- NOT verified until the live run: whether `Sale/client` answers for a payment made through a link, and what it returns before the customer pays (404/400 is treated as "waiting"). Payphone's optional external notification endpoint exists since T29 (see "Payphone external notification (T29)") but is unverified against the real Payphone; not done: tax breakdown (everything is sent as `amountWithoutTax`).
- LIVE smoke test (real API, 1-cent link). YOU run it with your own values; automated sessions must NEVER run it. It prints only the created URL and the HTTP status and status fields of the status query, never the token. It is `@Tag("payphone-live")` and runs only with `-Dpayphone.live=true` plus both variables (otherwise it is skipped, or fails with a clear message when the property is set but a variable is missing):

  ```
  TOKEN_PAYPHONE=... STORE_ID_PAYPHONE=... ./mvnw -B test -Dtest=PayphoneLiveSmokeTest -Dpayphone.live=true -Dgroups=payphone-live -DexcludedGroups=
  ```

  Export the two variables from your own `.env` in YOUR shell (for example `set -a; . ./.env; set +a`). Open the printed URL only if you want to pay the 1 cent; run it again afterwards to see the status change.
- Details, evidence and unverified points: `odd/tasks/payphone.md`.

## Statuses and history (T30a)
| Status | Meaning |
|---|---|
| `PENDING` | created, being processed with the provider (initial) |
| `QUEUED` | waiting for a slot to create the link (emitted by the link creation queue, T28a) |
| `AWAITING_PAYMENT` | link ready, waiting for the customer (not "customer is paying") |
| `APPROVED`, `DECLINED`, `CANCELED`, `EXPIRED`, `FAILED` | final, never change; each emits one webhook `transaction.<status>` |

In-flight = PENDING, QUEUED, AWAITING_PAYMENT (`TransactionStatus.IN_FLIGHT`): no webhook, reported as `pending`, counted by the monthly limits together with APPROVED (a canceled, expired, declined or failed payment frees its quota), considered by the reconciler and the overview. The only transitions are in `TransactionStatus.canTransitionTo`, applied by `Transaction.transitionTo` and `TransactionRecorder`, which writes the status, its `transaction_events` row and the webhook job in one DB transaction. Events are append-only (no setters, repository with save and reads only) and secret-free: enum codes plus a short provider status such as Payphone "2"/"3", never URLs, tokens or provider text. Reports have extra `canceled` and `expired` buckets; `approvalRate` is still approved / (approved + declined + failed). Migration V18 moved PENDING-with-link rows to AWAITING_PAYMENT. Details and mapping table: `odd/tasks/transaction-history.md`.

**Deadline rule (T30c).** One decision (`DeadlineOutcome`) for the VERIFY handler deadline (source WORKER) and the outbox deadline safety net (source SYSTEM): a link that was created and went unpaid ends `EXPIRED` (event `EXPIRED`, reason `LINK_TTL_ELAPSED`, webhook `transaction.expired`, report bucket `expired`); a link that was never created (crash between the DB commit and the provider initiation; PENDING or QUEUED, no payment URL) is a technical failure and ends `FAILED` (event `LINK_FAILED`, reason `LINK_CREATION_FAILED`, webhook `transaction.failed`, bucket `failed`, counted in `approvalRate`). Both free the monthly quota.

**Reading the history (T30b).** Three read-only endpoints. Merchant: `GET /api/v1/merchant/transactions/{publicId}/events` (X-API-Key, scope `transactions:read`, 404 for another tenant's id) answers `{ "transactionId": "<publicId>", "events": [ { fromStatus, toStatus, eventType, reasonCode, source, providerStatus, occurredAt } ] }`, oldest first (`occurred_at`, then insertion order); a transaction has at most four events, so no pagination. Admin (platform bearer token): `GET /api/v1/admin/transactions` (filters `tenantPublicId` (404 if unknown), `status`, `gatewayCode`, `externalId`, `createdFrom`, `createdTo` inclusive; `page`, `size` 1-100 default 20, `sort` createdAt|amount|status, default `createdAt,desc`) lists transactions of every tenant with `tenantPublicId`, `tenantName`, `tenantSlug` and a boolean `hasPaymentLink` (never the payment URL, client reference or metadata) in 2 SQL statements (data + count) whatever the number of tenants; `GET /api/v1/admin/transactions/{publicId}` returns the same item plus `events` (identical to the merchant timeline). To see why a payment ended where it did: read its timeline, the last event gives the final status, `reasonCode` and `source` (for example `PROVIDER_CANCELED` / `WORKER`, or `LINK_TTL_ELAPSED` / `SYSTEM`). No migration was needed: the existing `(created_at, status)` and `(tenant_id, created_at)` indexes serve the list.

## Gateway capabilities (T32)
**The adapter is the source of truth.** `PaymentGatewayAdapter.capabilities()` returns a `GatewayCapabilities` document (types `Capability` and `GatewayCapabilities` live in `gateways/domain`, so the dependency stays transactions -> gateways): a closed vocabulary (`LINK_PAYMENT`, `DIRECT_CHARGE`, `STATUS_QUERY`, `EXTERNAL_NOTIFICATION`, `BANK_CATALOG`, `REVERSAL`, `PARTIAL_REFUND`, `TOKENIZATION`, `INSTALLMENTS`) with typed parameters per capability (validated in code; counts use 0 = unlimited), currencies and an amount range. The default is derived from `flow()` plus `STATUS_QUERY` when `queryStatus` is overridden; `rateLimits()` is derived from the document (the on-demand interval stays a Payphone property). Declare only what the code does: Payphone declares link payment, status query and (T29) `EXTERNAL_NOTIFICATION` with `{approvalsOnly: true, pathSuffix: "NotificacionPago"}`, NOT `REVERSAL` (T33) until it exists. Parameter convention of `EXTERNAL_NOTIFICATION`: `approvalsOnly` (boolean: only approved payments are notified) and `pathSuffix` (ONE URL path segment, 1 to 64 of `[A-Za-z0-9_-]`, validated like every other parameter; the gateways module reads it to build the notification URL and knows no provider).

**The column is a mirror.** `gateways.capabilities` (JSON) and `capabilities_synced_at` are written at startup by `GatewayCapabilitiesSync` (an `ApplicationRunner`) only when the stored document differs semantically from the adapter's (key order and number types never count). It never creates or deletes catalog rows (an adapter without a catalog row is logged once), leaves a gateway without an adapter NULL (and clears a stale document), and a failure is logged once at WARN without driver text and never stops startup. The API cannot write it: a catalog create/patch body with `capabilities` or `capabilitiesSyncedAt` is 400. Merchant and widget views read the mirror; the `CapabilityGuard` reads the adapter.

**Tenants only restrict.** `tenant_gateways.disabled_capabilities` (JSON array of names) is set through the existing tenant-gateway create/patch (`disabledCapabilities`, validated against what the adapter supports, unknown or unsupported names are 400); responses add `effectiveCapabilities` (document minus disabled). `GET /api/v1/merchant/gateways` (scope `gateways:read`) lists the tenant's usable gateways with `code`, `name` and `effectiveCapabilities` only, and `GET /api/v1/checkout/session` has `features` (`bankSelection`, `linkPayment`, `directCharge`, booleans only).

**Adding a capability:** add the enum value, its parameter convention in `GatewayCapabilities` (and a test), declare it in the adapters that really implement it, and call `CapabilityGuard.require(tenantGateway, Capability.X)` before using it on an adapter: a missing or tenant-disabled capability answers 422 "The gateway does not support this operation for this tenant." The first real user will be T33. `SecondProviderCapabilitiesTest` (test-only BANKPAY: bank catalog, EUR, other limits) is the template and proves nothing in `src/main` knows it.

## Link creation queue (T28a)
**Budgets come from the adapter.** `PaymentGatewayAdapter.rateLimits()` (`GatewayRateLimits`: `linksPerMinute`, `statusQueriesPerMinute`, `onDemandCheckInterval`, `maxQueueWait`; 0 = unlimited keeps today's behaviour exactly: no queue, no state row) is the only source; Payphone fills it from `kodicia.gateways.payphone.links-per-minute=25` and `max-queue-wait=120s` (the queue wait is a policy, not part of the capability document). Nothing Payphone-specific is in shared code.

**Slots.** Table `gateway_rate_state` (V20, one row per tenant gateway, created lazily with `INSERT ... ON CONFLICT DO NOTHING`; it also holds `status_tokens` / `status_refilled_at` for the status-query budget, T28b) and `transactions.link_slot_at`. Inside the pay's DB transaction, after the TENANT lock and then under a short pessimistic lock of the state row (same lock-timeout hint and 503 mapping as the tenant lock; lock order tenant, then rate state, never the reverse): `slot = max(now, next_link_slot)`, `next_link_slot = slot + 60 s / linksPerMinute` (microseconds, rounded UP). A slot at most 1 s away: the link is created at once, synchronously, exactly as before (no `phase`, no `queue`). A later slot: the transaction is stored `QUEUED` (events `CREATED`, `LINK_QUEUED`, then `LINK_CREATED` by the worker), the job `INITIATE_LINK` is due at the slot, the VERIFY job is due 5 s after the slot, and the pay answers `200 {transactionPublicId, status: "PENDING", phase: "QUEUED", queue: {position, estimatedWaitSeconds}}` with no `action`. The job creates the link with the same failure handling as the synchronous pay (FAILED, `LINK_FAILED` / `LINK_CREATION_FAILED`, one webhook, VERIFY withdrawn), stores the link (its TTL starts at creation) and moves to `AWAITING_PAYMENT`. Deadline of a queued transaction: slot + link TTL + 2 min grace (a QUEUED transaction hitting it ends FAILED / `LINK_CREATION_FAILED`).

**Backpressure.** If `slot - now` is over `max-queue-wait` the pay is refused BEFORE anything is created (no transaction, event, job or slot; the session stays OPEN): `503 application/problem+json`, detail "The payment provider is busy. Please retry in a few seconds.", `Retry-After` = the wait rounded up, at most 60 s.

**Result endpoint.** `GET /api/v1/checkout/session/result` gains `phase` (`QUEUED` while waiting, `AWAITING_PAYMENT` while the link is ready, with `action`) and, while QUEUED, `queue` = `{position, estimatedWaitSeconds}` (position = 1 + QUEUED transactions of the same gateway with an earlier slot, one count query). Both are absent outside their phase and the on-demand provider check never runs while QUEUED. While AWAITING_PAYMENT the on-demand provider check is best effort: it is skipped, with no error and an unchanged answer, when the status budget has no token (see "Status budget and provider 429 (T28b)"). Not implemented by design: Redis, WebSockets, SSE (polling stays; see `odd/tasks/payphone-queue.md`).

## Status budget and provider 429 (T28b)
**Status-query budget.** Every provider status query of a LINK transaction (the VERIFY job and the on-demand check of `/session/result`) first takes a token of a per-gateway bucket kept in the same `gateway_rate_state` row (`status_tokens` NUMERIC(12,4), `status_refilled_at`): continuous refill of `statusQueriesPerMinute / 60` tokens per second, burst `min(5, statusQueriesPerMinute)` (a generic constant of the shared code: with Payphone's 25 per minute any 60 s window holds at most 5 + 25 = 30 queries, its own allowance), 0 = unlimited = no row touched. The token is taken in a SHORT separate transaction (JPQL `PESSIMISTIC_WRITE` with the lock-timeout hint, only that row, never the tenant lock) that commits BEFORE the provider call. No token: the on-demand check is skipped silently (answer unchanged, never goes into debt); the VERIFY job is DEFERRED (`JobOutcome.defer`: an explicit delay that is not a failed attempt, keeps its 5, 5, 10, 10, 15, 15, 30 s schedule position and its deadline) by a token PROMISED for later: the bucket may go into debt up to 5 minutes of refill (`StatusBudget.MAX_WAIT`, also cut at the job's deadline), so the first denied job waits one refill interval, the next one more, oldest first, no stampede; the job comes back (last_error "Status query budget: token reserved") and runs without taking a second token. The deadline never waits for the budget (finalization is decided before any query). A lock timeout on the row defers the job 5 s or skips the on-demand check; neither fails anything.

**Provider rate limit (HTTP 429).** `PaymentGatewayAdapter.isRateLimited(RuntimeException)` is the generic hook (default: the shared `ProviderRateLimitedException`; Payphone also flags its `PayphoneException` for HTTP 429). It is TRANSIENT and never finalizes a transaction: in the INITIATE_LINK job the transaction stays QUEUED, takes a new slot from the gateway queue no earlier than 30 s, 60 s, 120 s, 240 s, then 5 minutes (`LinkBackoff`) from now (`link_slot_at` updated by a repository update, `next_link_slot` moved past it so later pays queue behind it) and the job retries then, bounded only by its deadline (a still queued transaction then ends FAILED / `LINK_CREATION_FAILED`); a synchronous creation at pay time answered 429 is queued instead of failed (event `LINK_QUEUED`, answer 200 `phase: QUEUED`, INITIATE_LINK job in 30 s, next backoff 60 s); a status query answered 429 defers the VERIFY job 30 s (not an attempt, deadline unchanged), is ignored by the on-demand check, and puts the gateway's bucket 30 s of refill into debt. One WARN line per 60 s per gateway (`ProviderRateLimitLog`), never the token, store, URL or provider text (only fixed reason codes in `last_error` and events). Known limit: after a long worker outage the overdue INITIATE_LINK jobs run back to back (their slots are not re-assigned) and may exceed the provider budget for a moment; the 429 handling absorbs the provider's refusals, and the real fix for the status budget at scale is the external notification (T29, which only makes checks happen sooner and never bypasses the budget).

## Payphone external notification (T29)
**What it is.** Payphone can POST a JSON "notificacion externa" to a URL the merchant registers, only for APPROVED payments. It carries no token, header or signature, so it is treated as a HINT and never applied: its only effect is to make the check that was coming anyway happen now. Polling (the VERIFY job and the on-demand check) is unchanged and stays the fallback: notifications are approvals only, delivery is not guaranteed, and the VERIFY schedule is NOT slowed down automatically.

**Configure the public URL.** Set `kodicia.public-base-url` (property or `KODICIA_PUBLIC_BASE_URL`) to the public https address of this service, for example `https://billing.example.com` (a proxy path prefix such as `https://example.com/billing` is kept; `docker-compose.yml` does not pass it to the app container yet, T29 did not touch Docker files: add `KODICIA_PUBLIC_BASE_URL` to the app service environment when you run the stack with compose). It has no default and MUST be https: the application refuses to start with another value (the message never repeats it). While it is unset the admin view omits `notificationUrl` and carries `notificationUrlHint` saying so.

**Get the URL and register it (you do this).**
1. Platform token: `POST /api/v1/tenants/{tenantPublicId}/gateways/{publicId}/notification-key` for the tenant's Payphone gateway. It generates the endpoint key (32 random bytes, 43 base64url characters, stored in `tenant_gateways.notification_key`, UNIQUE) or ROTATES it: the old URL stops working at once. The response is the tenant gateway view with `notificationUrl` = `<base>/api/v1/webhooks/payphone/<key>/NotificacionPago` (also returned by `GET` and the list of that gateway). A gateway whose adapter does not declare `EXTERNAL_NOTIFICATION` (or whose tenant switched it off) answers 422 and shows no URL. The merchant API and the widget never show the key or the URL.
2. Paste that URL into Payphone's portal. Payphone's documentation (https://docs.payphone.app/notificacion-externa) says the URL must be HTTPS with a valid certificate and that the method must be named `NotificacionPago`; it does NOT say where in the portal it is registered (per store or per account), so look for the external-notification setting there or ask Payphone support. We read "the method is named NotificacionPago" as "the URL path ends in `NotificacionPago`", which is what the URL above does.

**What the endpoint does** (`POST /api/v1/webhooks/payphone/{endpointKey}/NotificacionPago`, public, outside every auth filter, documented in the `webhooks` Scalar group). It answers HTTP 200 with the JSON Payphone documents, exact keys `Response` and `ErrorCode`: `000` accepted (also for a reference we do not know and for a transaction already settled, so nothing reveals what exists and replays are idempotent), `111` the body could not be read (malformed JSON, not one object, or over 16 KB: decision: oversized is 111), `222` unexpected error (no detail), `444` `ClientTransactionId` missing or blank, `666` unknown endpoint key (checked first), `777` gateway disabled or inactive. There is no `333`. A database outage answers the standard 503 problem. It never calls Payphone while answering. The transaction is found by (tenant gateway of the key, `gateway_client_ref` = `ClientTransactionId`), so a key of one tenant can never touch another tenant's transaction.

**Effect, only for an AWAITING_PAYMENT transaction** (a QUEUED one has no link, a final one is done): the atomic `last_checked_at` claim of the on-demand check lets ONE notification per throttle window (Payphone's `on-demand-interval`, 3 s) through; the transaction's VERIFY job is made due now (one job per transaction; created when missing; a job that is running, or promised a budget slot for later, is left alone) and ONE status-neutral event `PROVIDER_NOTIFIED` (source `NOTIFICATION`, `providerStatus` = the fixed code `2` or `3`, `fromStatus` equals `toStatus`) is written through `TransactionRecorder`. The job still passes the status-query budget, asks Payphone with the tenant's own token and applies the answer through the guarded path; a job made due by a notification applies it with source `NOTIFICATION` (a fixed marker in the job's `last_error`, never payload data). A forged notification therefore approves nothing and costs at most one extra status query per transaction per window, within the 30 per minute budget.

**Personal data.** The body (email, phone, document, bin, card data, authorization code, ...) is read as a stream, only `ClientTransactionId` and the 2/3 `StatusCode` are taken and everything else is discarded unread: never stored, logged, put in events or job payloads, or answered. The only log line is the answer code at DEBUG.

**Verified vs unverified.** Verified by tests with the loopback fake only: every answer code and its exact JSON, the hint-only effect, idempotence, tenant isolation, the spoof-flood bound, the personal-data scan of logs and every table, the public path, H2 and real PostgreSQL. NOT verified (Payphone does not document it): where the URL is registered in the portal, whether sandbox or test payments send notifications, retries, timeouts, ordering, any signature or IP list, and that Payphone accepts our answer shape and HTTP 200 for every code. Check all of it with a real 1-cent payment once the URL is registered.

## Testing the whole flow (T34)
**What exists.** A vanilla widget in the sibling project `../kodicia-widget` (custom element plus a DOM-free core, `node --test`, no dependencies) and a dev-only end-to-end harness in `dev-tools/e2e/` with its compose file `docker-compose.e2e.yml` at the repository root (never part of the production image). The harness runs the REAL application with a FAKE Payphone (`FakePayphone.java`) as the compose project `kodicia-e2e` (own network `kodicia-e2e-net`, volume `kodicia-e2e-pgdata`, loopback ports 5434 db, 8082 app, 8090 fake, 8099 demo), so it never touches your `kodicia-billing` stack.

**Sequence** (every script runs from any directory, prints no secret, uses throwaway values generated by `openssl rand` into the git-ignored `dev-tools/e2e/.env.e2e`):
```
bash dev-tools/e2e/up.sh        # build + start + wait healthy
bash dev-tools/e2e/seed.sh      # tenant, key, PAYPHONE gateway with fake credentials
bash dev-tools/e2e/run-e2e.sh   # 9 scenarios (happy, cancel, 401/403, queue, idempotency, CORS, notification hint, login lockout + real 429, key rotation), exit 1 on FAIL
bash dev-tools/e2e/demo.sh      # optional: demo page on 127.0.0.1:8099 + api-base, public key and a fresh token
bash dev-tools/e2e/down.sh      # remove everything of kodicia-e2e, verify nothing remains
```
**Against the REAL Payphone:** `dev-tools/e2e/seed-real.sh`, run by you with `TOKEN_PAYPHONE`, `STORE_ID_PAYPHONE`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `API_BASE` in your shell (it never reads a `.env`), after rebuilding your own stack to the current code (migrations V14 to V22 apply). Steps, safety notes and troubleshooting: `dev-tools/e2e/README.md`. Evidence: `odd/tasks/widget-e2e.md`. Notes: the checkout preflight echoes any well-formed origin (it cannot know the tenant) and the real origin check is the 403 on the actual request; the e2e stack uses `links-per-minute=12` so a burst queues visibly. Not verified: the real Payphone and the widget DOM layer (check the demo page in a browser).

## Rate limiting (T36a)
In-memory token buckets (package `com.kodicia.billing.ratelimit`), no new dependency, no Redis. The durable login lockout (T36b) is documented in "Durable login lockout (T36b)" at the end of this section.

**Read this first.**
- **N instances:** every limit is per application instance, so with N instances the effective limits are N times larger. A shared store such as Redis would make them global; it is NOT built.
- **Proxy:** the client address is `request.getRemoteAddr()` ONLY. `X-Forwarded-For`, `Forwarded`, `X-Real-IP` are never read (spoofable). Behind a proxy or load balancer set `server.forward-headers-strategy` (the same setting `allowedIps` needs) or every client shares the proxy's bucket.
- **Disable:** `KODICIA_RATELIMIT_ENABLED=false` (property `kodicia.ratelimit.enabled`) removes the filters, the registry and the sweeper entirely; the `RateLimitStats` bean stays. The test profile runs with it OFF; dedicated tests switch it on with tiny limits.
- **Fail open:** if the limiter throws internally the request is served normally (never a 5xx) and ONE line per minute is logged with the exception class name only (no message, no subject, no stack trace). The durable lockout (T36b) fails closed instead (503).

**Properties** (`kodicia.ratelimit.*`; every limit is `<name>.per-minute` plus `<name>.burst`; `burst` defaults to `per-minute`; `per-minute=0` disables that one limit; negative or above 1 000 000 refuses to start; values below are the defaults):

| Property | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Master switch (`KODICIA_RATELIMIT_ENABLED`). |
| `pepper` | unset | Optional base64 secret (at least 16 bytes) keying the in-memory subject hashes (HMAC-SHA256). Unset means plain SHA-256: nothing readable in a heap dump, but a low-entropy subject (an IPv4, an e-mail) can be confirmed by hashing a guess. Separate from every other secret; rotating it only resets the buckets. |
| `max-buckets` | `50000` | Hard cap on live buckets (about 12 MB): the memory bound against unique-key floods. At the cap 10% go first (full buckets, then least recently used) and the current request is still evaluated. |
| `sweep-enabled`, `sweep-interval-ms` | `true`, `30000` | The scheduled sweep that drops idle (full again) buckets; has its own scheduling switch, independent of the outbox. |
| `ip.per-minute` | `600` | Coarse bucket per client address, on EVERY request except the never-limited paths. |
| `login-ip.per-minute` | `20` | Both login endpoints (`/api/v1/auth/**`), per client address. |
| `merchant-key.per-minute`, `.burst` | `600`, `100` | Per API key (hash of `X-API-Key`), checked BEFORE the key is looked up. |
| `merchant-create-session.per-minute` | `120` | `POST /api/v1/merchant/checkout-sessions`, per API key (in addition to the line above). |
| `merchant-invalid-ip.per-minute` | `60` | Per client address for requests whose key is invalid. Checked BEFORE the lookup, charged AFTER a 401 (a missing, blank or oversized key is charged at once). Side effect: while an address has used up this allowance, even a VALID key from that same address gets 429 until it refills (a shared NAT address with an attacker behind it can lock out its neighbours for a minute). |
| `widget-token.per-minute` | `120` | Per checkout session token (the widget polls about 30 times a minute). Never for a CORS preflight (it has no token). |
| `widget-ip.per-minute` | `300` | Per client address on the widget API (preflights count only here). |
| `webhook-key.per-minute` | `120` | Per notification endpoint key (the path segment after the provider; case is part of the key). |
| `webhook-ip.per-minute` | `300` | Per client address on `/api/v1/webhooks/**`. |
| `admin-user.per-minute` | `600` | Per platform user (token subject), AFTER authentication; unauthenticated admin attempts only count in `ip`. |

**Never limited:** `/actuator/**` (health probes), `/v3/api-docs/**`, `/scalar/**`. Everything else counts in the coarse `ip` bucket, including unknown paths. Path variants (trailing slash, `//`, dot segments, `;params`, percent-encoding, case, even malformed escapes) are classified with exactly the matchers the authentication filters use (`RequestPaths`), so a bypass spelling cannot dodge its bucket; `RateLimitPrefixesMatchAuthFiltersTest` keeps both in step.

**The 429.** `application/problem+json`, `{"type":"about:blank","title":"Too Many Requests","status":429,"detail":"Too many requests. Please retry later.","instance":"<path>"}` and `Retry-After: <whole seconds, 1..3600>` (the longest refill wait among the empty buckets). Identical for every surface; it never names the subject (for `/api/v1/webhooks` the `instance` is the bare prefix because the path holds the secret endpoint key); never a 401. A request is limited if ANY of its buckets is empty and then consumes from NONE (tokens already taken are given back). Widget 429s echo a well-formed single `Origin` plus `Access-Control-Expose-Headers: Retry-After` (the limiter has no tenant to ask, and the preflight filter already echoes any well-formed origin), so the browser can read the status; other surfaces carry no CORS header.

**Order.** The pre-auth limiter is filter order 5 (before platform 8, preflight 9, API key 10, checkout token 11), so a limited request never causes a database lookup (proved with Hibernate statistics in `RateLimitNoDatabaseAccessTest`). The per-admin-user limiter is order 12, after `PlatformAuthenticationFilter`.

**Not verified:** behaviour under real multi-instance deployment and real proxies (only one instance and MockMvc were exercised), and the limits' fitness for production traffic (the defaults are generous guesses; watch `RateLimitStats` once observability lands).

### Durable login lockout (T36b)
Brute-force protection per (account, address) PAIR, stored in the database (migration `V22__login_attempts.sql`, table `login_attempts`), shared by both login endpoints through `LoginService` (`PLATFORM` and `TENANT` kinds). The `users` and `platform_users` tables are not touched. Unlike the in-memory buckets it is DURABLE and GLOBAL: with N instances the pair counters are shared (the lock survives a restart), the per-IP login bucket stays per instance.

**Policy** (`kodicia.ratelimit.lockout.*`; it applies only when `kodicia.ratelimit.enabled` AND `lockout.enabled` are true; values are the defaults):

| Property | Default | Meaning |
|---|---|---|
| `enabled` | `true` | The lockout's own switch (`kodicia.ratelimit.enabled=false` switches it off too). |
| `max-failures` | `5` | Failed attempts inside one window that lock the pair. |
| `window` | `15m` | The failure counter restarts when this long passed since the first failure of the window. |
| `duration` | `15m` | The first lock; every repeated lockout doubles it (15, 30, 60 min ...). |
| `max-duration` | `1h` | The doubling stops here. |
| `retention` | `24h` | Idle pairs are deleted after this long; and a pair whose last lock is this old starts over at `duration` (the lockout memory is forgotten). Must not be below `max-duration`. |
| `cleanup-enabled`, `cleanup-interval-ms` | `true`, `3600000` | The scheduled clean-up (own scheduling switch; OFF in tests, which call `LoginAttemptCleanup.deleteExpired()`). |

**How it behaves.** A pair is (kind, hash of the trimmed lower-cased e-mail, hash of the client address). The address is `request.getRemoteAddr()` only (the controller passes it to `LoginService.login`; `X-Forwarded-For` is never read, so behind a proxy set `server.forward-headers-strategy`). Subjects are never stored or logged in clear: both are hashed with the same `SubjectHasher` as the in-memory keys (HMAC-SHA256 with `kodicia.ratelimit.pepper` when set, plain SHA-256 otherwise; each under its own prefix). Flow of a login: (1) the pair row is read WITHOUT locking; (2) the credentials are ALWAYS verified exactly as without a lockout (one BCrypt run, dummy hash for an unknown e-mail, 72-byte rule): a lock never shortens the work, so timing does not reveal it; (3) a locked pair gets the SAME generic 401 (`Invalid credentials.`, identical body and headers) even with the correct password, nothing is recorded, the lock is never extended and the user's `last_login_at` is not touched; (4) a bad credential on an unlocked pair is recorded under a short row lock (JPQL `PESSIMISTIC_WRITE` with the `kodicia.limits.lock-timeout-ms` hint, row created lazily with `INSERT ... ON CONFLICT DO NOTHING` like `gateway_rate_state`), re-checking under the lock whether the pair got locked meanwhile; reaching `max-failures` locks the pair until `now + min(duration x 2^lockouts, max-duration)`, counts the lockout and restarts the failure counter (the 5th failing answer is itself an ordinary 401); (5) a good credential deletes the pair's row. A lock ends exactly at `locked_until`. Locking a PAIR (not the account) means an attacker cannot lock a legitimate user out from other addresses. The per-IP login bucket (`login-ip`, 20 per minute) answers 429 BEFORE any of this and a limited request is never counted as a failure. Public docs only say that repeated failures get that address "temporarily blocked"; the thresholds are here.

**Remembering and forgetting repeat lockouts.** `lockouts` counts the locks of the pair and `last_lockout_at` the last one. On the next failure after the lock ended, `lockouts` is reset to 0 if the last lock is at least `retention` old; the clean-up deletes pairs whose last failure AND end of last lock are older than `retention` (their memory goes with them). A pair that keeps failing without reaching the threshold is not deleted, but its lockout memory still expires by the first rule.

**Fail closed.** If the lockout store cannot be read or written the login answers the standard 503 (`Retry-After: 5`, never a 401, never a token): a connection failure and a lock timeout on the pair row are rethrown to the existing resolver (the lock timeout gets the existing "account is busy" 503); any other unexpected error is turned into the same connection-class 503 and logged at most once a minute with the exception class name only. Only the in-memory limiter fails open.

**Clean-up and observability.** `LoginAttemptCleanupScheduler` (every `cleanup-interval-ms`) deletes the idle pairs; during a database outage it logs one collapsed WARN (no stack trace) and resumes. `RateLimitStats`: `login-lockout` (`allowed` = attempts whose pair was not locked, `limited` = attempts answered 401 because the pair was locked) and `login-lockout-started` (`allowed` = locks started); no subject in any name.

**Manual unlock.** There is NO unlock endpoint and it is not a feature to expose. If ever needed, delete the row of the pair from `login_attempts` (identify it by the hashes, not by e-mail: compute them as described above or clear the whole table); otherwise the lock ends by itself (at most 1 hour) and the rows expire after `retention`.

## Test context budget

The suite runs many distinct Spring test contexts (every different combination of `@SpringBootTest`/slice type, `@TestPropertySource`, `@Import`, `@MockitoBean` and active configuration is its own context, each with its own H2 database and a 10-connection pool; the Postgres group has one pool per context too).

- Known H2 problem: H2 2.4.x caches the evaluation of a CHECK constraint (for example `outbox_jobs ... IN (...)`) together with the FIRST session that evaluated it. If the context cache is full and the context that owns that first session is evicted, later inserts into such a table fail with `Check constraint invalid ... database has been closed`. Reproduction (3 errors): `./mvnw -o -B test -Dtest='OutboxOutageTest,OutboxDeferralTest' -Dspring.test.context.cache.maxSize=1` on a tree WITHOUT `src/test/resources/spring.properties`, or the same command with no `-D` after setting that file's value to `1`.
- Protection (it does NOT cure H2): `src/test/resources/spring.properties` sets `spring.test.context.cache.maxSize=100` (Spring's default is 32), so the default run never evicts. Spring reads a local `spring.properties` BEFORE JVM system properties, so a `-Dspring.test.context.cache.maxSize=...` on the command line does NOT override it (with the file present the forced `=1` command above passes: that is the file working, not the bug gone). `TestContextCacheSettingsTest` fails if the file is removed or lowered to 32 or less. To reproduce the failure again, lower the value in the file temporarily.
- Rules for new tests: reuse the existing base classes (`RateLimitIntegrationTestBase`, `LoginLockoutContextBase`, `TransactionsTestSupport`, `PgIntegrationTest`, the `Pg*` subclasses pattern) and avoid inventing new distinct contexts (one new `@TestPropertySource` value = one new context). Prefer plain unit tests and `ApplicationContextRunner` for configuration checks. If you must add a context, share it through a base class used by several test classes.

## Encryption key rotation, crypto core (T37a)

(Part 1 of T37; the REENCRYPT job, run table, admin endpoints and the operator runbook come with T37b.)

- **Format.** New writes are `<keyId>.<base64(IV[12] || ciphertext || tag[16])>` (key id `[a-z0-9]{1,8}`, so at most 9 extra characters; verified to fit `webhook_secret_encrypted` VARCHAR(500) and `token_encrypted` VARCHAR(512)). The key id bytes are bound as GCM additional authenticated data. Values WITHOUT a prefix are LEGACY (everything written before this change): read with key `k0` and NO AAD. A dot in a stored value always means v2 (standard base64 has none); a dotted value with a bad prefix is malformed and never decrypts.
- **Compatibility.** With only `GATEWAY_CREDENTIALS_KEY` set nothing changes for the operator: the application starts exactly as before, every stored value stays readable, and new writes become `k0.<...>`. An OLDER build cannot read `k0.` values (it would fail to base64-decode them), so do not roll back to a pre-T37 build after the new one has written secrets.
- **Keyring.** `GATEWAY_CREDENTIALS_KEY` (`gateway.credentials.key`) is key `k0`. Optional extra keys: `KODICIA_CRYPTO_KEYS=k1:<base64>,k2:<base64>`; active key for new writes: `KODICIA_CRYPTO_ACTIVE_KEY_ID` (default `k0`). Startup fails with a fixed message (never echoing a value) for: bad base64, not exactly 32 bytes, duplicate ids, `k0` in the list, an id outside `[a-z0-9]{1,8}` (or `legacy`/`unknown`), empty entries, an unknown active id. A blank `GATEWAY_CREDENTIALS_KEY` is accepted ONLY together with `KODICIA_CRYPTO_KEYS` and a non-`k0` active id (the final retirement step, after re-encryption).
- **Unknown key id** (a stored value names a key that is not configured): `UnknownKeyIdException` (an `IllegalStateException`, fixed message). Charge and webhook jobs RETRY with their existing fixed reasons, the link flow reports a link failure / no credentials, and the idempotent replay answers the fixed 503 (never 500).
- **Registered encrypted columns** (`crypto/EncryptedColumn`, one bean each): `tenant_gateways.credentials_encrypted`, `tenant_settings.webhook_secret_encrypted`, `idempotency_keys.token_encrypted`. A new encrypted column MUST be registered: `EncryptedWritersGuardTest` fails when production code encrypts for an undeclared column (see its Javadoc).

## Encryption key rotation, operator runbook (T37b)

Part 2 of T37: the re-encryption job, the run table (migration V23 `crypto_rotation_runs`), the three admin endpoints and the e2e scenario 9. The crypto core (format, keyring, registry) is the T37a section above.

### What is encrypted, and what is not
Exactly three columns, all rotated by the same job (the registry `EncryptedColumns`; a guard test fails if production code encrypts for any other):
- `tenant_gateways.credentials_encrypted` (each tenant's provider credentials),
- `tenant_settings.webhook_secret_encrypted` (the webhook signing secret),
- `idempotency_keys.token_encrypted` (replay tokens, live at most 24 h).

Out of scope: rotating `JWT_SECRET` (changing it and restarting invalidates every session; access tokens last 60 minutes, so nothing is lost but logins), per-tenant keys, and KMS/Vault (the keyring in `crypto/Keyring` is the seam where a KMS lookup would plug in). The password hashes, the API key hashes and `KODICIA_RATELIMIT_PEPPER` are not encrypted data and are not affected.

### The procedure, step by step
1. **Generate** a new key: `openssl rand -base64 32`. Store it in your secret manager first.
2. **Add it** to the configuration without removing anything: `KODICIA_CRYPTO_KEYS=k1:<the new key>` (more keys: `k1:...,k2:...`). Keep `GATEWAY_CREDENTIALS_KEY` (it is `k0`) unchanged.
3. **Activate it**: `KODICIA_CRYPTO_ACTIVE_KEY_ID=k1`. From now on every NEW secret is written under `k1`; the old ones are still read with the key their value names.
4. **Restart** the application (a bad key, a duplicate id or an unknown active id stops the start with a fixed message that never prints the key).
5. **Check**: `GET /api/v1/admin/crypto/status` (platform token). It shows `keyIds` (ids only), `activeKeyId` `k1`, and per column the exact number of values under each key id, including `legacy` (written before rotation existed, read with `k0`) and `unknown`.
6. **Dry run**: `POST /api/v1/admin/crypto/reencrypt?dryRun=true` (202). It decrypts and verifies everything and reports what it would do; it writes nothing to the encrypted columns. Watch `lastRun` in the status until it is `COMPLETED`; investigate any `UNKNOWN_KEY` or `CORRUPT` count (those values cannot be read today and the real run would leave them as they are).
7. **Run it**: `POST /api/v1/admin/crypto/reencrypt` (optional `batchSize`, 1 to 1000, default 200). It returns 202 at once and works in the background, one batch every few seconds, resumable and safe to run on several instances. Watch `GET .../status` until `lastRun.status` is `COMPLETED` and the counts of the old ids are 0. `POST .../reencrypt/cancel` stops it after the current batch if you need to.
8. **Retire the old key only when the status says so**: `retirableKeyIds` lists the keys that no stored value uses in ANY column (`k0` additionally needs `legacy` = 0). Never remove a key that is not listed: every value still under it would become unreadable.
9. **Remove it**: delete the old key from the configuration (for `k0`: set `GATEWAY_CREDENTIALS_KEY` to blank AND keep `KODICIA_CRYPTO_KEYS` with at least the active key; this combination is accepted only for that purpose) and restart. The status afterwards must still show every count under the remaining key(s).
10. **Keep the old key backed up** in the secret manager until you are sure nothing (a database backup, a replica, a rollback image) still needs it. A database backup taken before the rotation can only be read with the old key.

### What the job does and guarantees
- Per row: decrypt, encrypt under the ACTIVE key, VERIFY by decrypting the new value and comparing it in memory, then replace with a compare-and-set (`WHERE id = ? [AND version = ?] AND column = <old value>`). A normal request that changed or locked the row meanwhile always wins (reported as `CONFLICT`; a bounded follow-up pass, three passes in total, re-encrypts the newer value). Values that cannot be read are left untouched and counted: `UNKNOWN_KEY` (the key id is not configured) and `CORRUPT` (cannot be decrypted or failed verification). They never cause an endless scan.
- One batch per outbox job execution, then the job defers itself, so the worker keeps serving charges and webhooks in between. Progress and the re-encrypted rows commit together, so a crash or a restart resumes from the stored position and never double counts. A database outage defers the job (one collapsed WARN, no stack trace) and nothing wrong is stored. A run not finished after 7 days is failed by the job deadline, which frees the slot.
- Exactly one run at a time (a unique `active_marker` in V23): a second start answers 409. Nothing secret is ever stored in the run record, the job, the logs or a response.

### Endpoints (platform token, `/api/v1/admin/crypto`, documented in the Scalar admin group)
| Call | Answer |
|---|---|
| `GET /status` | 200 `{keyIds, activeKeyId, columns[{name, counts{<id>.., legacy, unknown}}], retirableKeyIds, lastRun}` |
| `POST /reencrypt?dryRun=&batchSize=` | 202 with the run (`runId`, `status` RUNNING, ...); 400 bad `batchSize`/`dryRun`; 409 a run is active; 422 every secret is already under the active key |
| `POST /reencrypt/cancel` | 200 with the run (`cancelRequested` true; it ends CANCELED at the next batch boundary); 409 when no run is active |

Any platform user may call them today. A dedicated permission, `crypto:rotate`, is planned with the roles work (T40).

### Rollback
- **Before step 7** (nothing re-encrypted): set `KODICIA_CRYPTO_ACTIVE_KEY_ID` back to `k0` (or remove the keys) and restart. Values written under `k1` meanwhile need `k1` to be read: keep `k1` configured (active `k0`) until a re-encrypt run back to `k0` is done, or until the status shows its counts are 0.
- **After a run**: to go back to the old key, set it active again, keep BOTH keys configured, run `POST /reencrypt` (the same job now moves everything back) and only retire `k1` when the status lists it in `retirableKeyIds`.
- **Builds older than T37 cannot read v2 values** (`<keyId>.<base64>`): a pre-T37 build fails on any value written since T37a (even with the default configuration, which writes `k0.<...>`). Do not roll the application image back past T37 after it has written secrets; restoring a database backup taken before T37 together with the old build is the only way back.
- A run that is stuck can be canceled; a canceled or failed run leaves every row either fully re-encrypted or untouched, so a new run simply continues.

### e2e scenario 9
`run-e2e.sh` runs scenarios 1 to 8 (phase 1), then appends a freshly generated second key and the active id `k1` to the git-ignored `.env.e2e` (never printed), RECREATES ONLY the `kodicia-e2e-app` container and waits until it is healthy, then runs scenario 9 (phase 2): status shows `[k0, k1]` with `k1` active, a dry run changes nothing, the real run completes with the old counts at 0 and `k0` retirable, a payment is APPROVED with the re-encrypted gateway credentials, and the webhook job's recorded reason is `BLOCKED_ADDRESS` (not `SECRET_UNAVAILABLE`), which proves the re-encrypted secret was decrypted. A second run of `run-e2e.sh` finds the stack already rotated and still passes (the `422` "nothing pending" is the expected answer there). Details: `dev-tools/e2e/README.md`.

## 8. Done
| Area | Notes |
|---|---|
| tenants, users | CRUD-style endpoints without deletion; disabling is a flag; passwords BCrypt |
| apikeys | scopes, secret shown once (SHA-256), editable `allowedIps`, public key pair and rotation |
| gateways | global catalog plus per-tenant enablement; credentials AES-GCM encrypted, never returned |
| configurations | per-tenant settings (webhook URL, `allowedOrigins`) and USD limits; Ecuador calendar month |
| auth | merchant API (`/api/v1/merchant/**`) with `X-API-Key`; widget API with `X-Checkout-Token` + `X-Public-Key` and per-tenant Origin check; platform admin API with JWT |
| transactions | checkout sessions bound to their API key, pay, limits enforcement (locked), free `metadata` JSON, per-API-key idempotency |
| outbox | charges in PostgreSQL with retries, stale-lock recovery, reconciler |
| webhooks | HMAC-SHA256 per tenant, one-time secret reveal, SSRF guard, delivery pinned to the validated IP |
| payphone | first real gateway (T25), payment-link flow |
| reports | admin reports across tenants |
| hardening | verified on real PostgreSQL; DB outage handling; Docker stack; T27 removed the key/session factories that could store NULL |
| docs | springdoc plus scalar-webmvc |

## 9. Decisions that are not obvious from the code
- Checkout-session flow (Stripe style): the tenant's backend creates a session with its secret API key and receives a one-time token; the browser only holds that token plus the public key.
- Transactional outbox in PostgreSQL instead of Redis, so charges survive a backend crash.
- `allowedIps` is for server-to-server calls. The browser widget is controlled by `allowedOrigins`; the CDN IP is irrelevant.
- The pay endpoint answers `PENDING`; the final result is applied by the outbox worker (CHARGE job) or learned by the VERIFY job (link gateways) and delivered to the tenant by webhook.
- The user integrates the real payment gateways himself: only the `PaymentGatewayAdapter` interface plus Payphone exist.
- Migrations are frozen. Nullable `api_keys.public_key` and `checkout_sessions.api_key_id` stay for pre-V15 rows; only the Java factories forbid creating new ones.

How to add a provider: create a package next to `transactions/payphone` with a `PaymentGatewayAdapter` bean (unique `code()`, `flow()`, `initiate`/`queryStatus` for LINK or `charge` for SERVER_CHARGE), a `GatewayCredentialsRule` bean for the same code (fixed error text, never the values; without one any JSON object is accepted), `clientReferenceLength()` (exact length of the short reference, at most 15, the column width) and `capabilities()` (what it can do, see "Gateway capabilities (T32)"; `rateLimits()` is derived from it, override it only to change the on-demand interval), and any `@ConfigurationProperties` it enables in its own config class. Nothing outside that package changes: `ProviderIsolationArchitectureTest` fails if shared code imports a provider package or branches on `"PAYPHONE"`, and `SecondProviderContractTest` (test-only ACMEPAY) is the template.

## 10. Pending (priority order)
1. Dashboard authentication beyond the platform admin token: refresh tokens, roles, CORS for the dashboard origin.
2. Run the Payphone live smoke test (user) and settle the unverified points above.
3. Widget, built last: vanilla TypeScript web component from a CDN in a sibling folder; sends `X-Checkout-Token` and `X-Public-Key`, opens the Payphone link in a new window, polls `/session/result`.
4. Real gateway adapters other than Payphone (the user does these).
5. A real TLS webhook delivery has no test.
6. Overdue INITIATE_LINK jobs after a long worker outage, and promised status tokens redeemed late, can exceed the per-minute budget because slots are not re-assigned; handled today only by the provider-429 backoff.
7. Register the notification URL in the Payphone portal (user) and verify the external notification live; until then it is unverified and polling is the only proven path.

## 11. Working rules used so far
- Test-first (observe RED before implementation), one feature document per task in `odd/tasks/`.
- Conventional commits split by work unit, no AI attribution.
- Never read or print the real `.env`; never run the live smoke test or compose from automated sessions.

## Metrics: how to add a series (T39a)
Code lives in `com.kodicia.billing.observability`. One `MeterBinder` bean per area registers that area's series (see `BusinessGauges`, `HookMeters`); a counter or timer is incremented from business code through a one-line static hook (`KodiciaMetrics`), which writes to Micrometer's global registry, so constructors do not change. To wire a new area: add a `MeterBinder` bean there, add its hook, and extend `MetricsFlowsTest`. `RateLimitMeters` is the example for stats that already live in a bean: it reads `RateLimitStats` through `FunctionCounter`s, so the limiter itself has no hook. Hard rule: label values come from a closed set in code (enum names, gateway codes); never a tenant, transaction id, e-mail, IP, token or URL. Gauges are fed by `BusinessGaugesScheduler` (15 s, grouped queries, quiet during a database outage); a scrape never queries the database.
Catalog: `kodicia_transactions{status}`, `kodicia_transactions_in_flight{status}`, `kodicia_oldest_in_flight_seconds`, `kodicia_outbox_jobs{type,status}`, `kodicia_outbox_oldest_due_seconds{type}`, `kodicia_outbox_dead_jobs{type}`, `kodicia_payment_queue_depth{gateway}`, `kodicia_provider_calls_seconds{provider,operation,outcome}` (histogram), `kodicia_webhook_deliveries_total{result}`, `kodicia_login_failures_total{kind}`, `kodicia_idempotency_replays_total`, `kodicia_ratelimit_requests_total{bucket,result}` (bucket = the fixed rate-limit bucket names plus `login-lockout`; result allowed or limited), `kodicia_login_lockouts_started_total`, plus the built-in JVM, Hikari, `http_server_requests` (URI template) and scheduled-task series. Logs: `KODICIA_LOG_FORMAT=json` selects Spring Boot's structured logging (logstash layout); every request has an `X-Request-Id` (kept only if `[A-Za-z0-9._-]{1,64}`, else generated) in the response header and the `requestId` log field.

## Observability overlay (T39b)
Start the base stack first, then the overlay (it joins the base network as an EXTERNAL network, so one combined first `up` cannot work): `docker compose up -d`, then `GRAFANA_ADMIN_PASSWORD=... docker compose -f docker-compose.yml -f docker-compose.observability.yml --profile observability up -d`. With the e2e compose set `KODICIA_APP_NETWORK=kodicia-e2e-net` (default `kodicia-billing-net`). Everything listens on 127.0.0.1: Prometheus 9095, Alertmanager 9096, Grafana 3005 (`admin` + `GRAFANA_ADMIN_PASSWORD`, required, no default). Files: `ops/observability/` (prometheus.yml, rules/kodicia.yml with 13 alerts and a runbook comment each (plus promtool unit tests in `ops/observability/tests/`), alertmanager.yml with a NULL receiver and commented Slack/e-mail examples, Grafana provisioning, dashboard `Kodicia billing`). Images pinned: prom/prometheus:v3.5.0, prom/alertmanager:v0.28.1, grafana/grafana:11.6.0. Hikari metrics are named `hikaricp_connections*` (not `hikari_*`). DB readiness is not a metric: the dashboard and `KodiciaReadinessDegraded` derive it from the Hikari pool (no connections, or acquisition timeouts); the container healthcheck (readiness on 8081) is the authoritative signal. After editing a rule file run `docker compose restart prometheus` (rules are bind-mounted read-only, there is no reload endpoint).

## Operations (T39c)
**Ports (all on 127.0.0.1).** App API 8080 (`APP_PORT`); management 8081 inside the container only, NOT published (actuator `health` with the probes plus `prometheus`; the main port answers 404 for `/actuator/**`); Prometheus 9095, Alertmanager 9096, Grafana 3005. Metric catalog, the cardinality rule and how to add a series: "Metrics: how to add a series (T39a)". The observability stack and its files: "Observability overlay (T39b)".

**Start order.** The overlays join the app's network as an EXTERNAL network (`KODICIA_APP_NETWORK`, default `kodicia-billing-net`, `kodicia-e2e-net` for the e2e compose), so the base stack always starts first:
```
docker compose up -d
GRAFANA_ADMIN_PASSWORD=... docker compose -f docker-compose.yml -f docker-compose.observability.yml --profile observability up -d
DB_USERNAME=... DB_PASSWORD=... docker compose -f docker-compose.yml -f docker-compose.backup.yml --profile backup up -d backup
```
(Use the same `--env-file`/environment you use for the base stack; the overlays have no `env_file`.)

**Alerts** (`ops/observability/rules/kodicia.yml`, a runbook comment on each; first response):
- `KodiciaAppDown`: check `docker compose ps` and `logs app`; a restart loop usually means a bad secret or database.
- `KodiciaReadinessDegraded`: database unreachable or pool exhausted; check the db container, then Hikari panels. Fires when the pool has no connection, or connection timeouts grow while no idle connection exists; it resolves about 15 to 30 s after the database is back (T39d: the old `increase(timeouts[2m])` expression kept it pending/firing for 2 to 2.5 min after recovery).
- `KodiciaOutboxDeadJobs`: a job exhausted its retries; read `outbox_jobs.last_error` (fixed reason codes), fix the cause, then re-queue by hand.
- `KodiciaOutboxBacklogOld`: the worker is stuck or the provider is slow; check the worker logs and provider panels.
- `KodiciaOldestInFlightTransaction`: a payment waits over 30 min; check VERIFY jobs and the provider status.
- `KodiciaPaymentQueueDeep`: more than 50 queued links; the provider budget is the limit, expect waits.
- `KodiciaProviderErrorRatioHigh`: provider 5xx or 429; check the provider status page, the app already backs off.
- `KodiciaPaymentFailureRatioHigh`: more than 20% FAILED; look at `transaction_events` reason codes for one cause.
- `KodiciaHttp5xxRatioHigh`: look at error logs by `requestId`; a recent deploy is the first suspect.
- `KodiciaHikariPendingConnections`: pool saturated; look for slow queries or locks before raising the pool size.
- `KodiciaLoginFailureSpike`: probable credential stuffing; check by `kind`, consider blocking at the proxy.
- `KodiciaRateLimitRejectionRatioHigh` (T39d): one rate-limit bucket answers 429 to more than 20% of its requests for 10 min (at least 30 requests in 5 min; `login-lockout` excluded). The `bucket` label says where; read the 429 access logs by `requestId` (addresses are never in metrics) and raise `kodicia.ratelimit.<bucket>` only for legitimate traffic.
- `KodiciaLoginLockoutSpike` (T39d): more than 5 login lockouts started in 15 min; probable credential stuffing or a broken client with a stale password; users unlock by themselves after `kodicia.ratelimit.lockout.duration`.
Rule unit tests (offline): `docker run --rm --network none --entrypoint promtool -v "$PWD/ops/observability:/o:ro" prom/prometheus:v3.5.0 test rules /o/tests/kodicia-rules-test.yml`.
Alerts go to a NULL receiver until you add Slack or e-mail in `ops/observability/alertmanager.yml` (commented examples there).

**Backups (`docker-compose.backup.yml`, `ops/backup/`).** The `backup` service (postgres:16-alpine, no published ports) writes `kodicia-<UTC>.dump` (`pg_dump -Fc`) and `kodicia-<UTC>.manifest` (checksum, Flyway history and table counts before and after the dump) to the named volume `backup-data`, atomically (temp name, rename), every `BACKUP_INTERVAL_SECONDS` (default 86400) and deletes files older than `BACKUP_RETENTION_DAYS` (default 14) only after a successful backup. Implied RPO: one interval (up to 24 h of payments by default; shorten the interval if that is too much). Encryption (fail closed, T39d): the dumps hold personal data and encrypted secrets, so `backup.sh` REFUSES to write an unencrypted dump. It logs an ERROR, exits 1 in run-once mode, and in the loop mode keeps looping each interval without writing and without deleting old backups. Encryption needs `BACKUP_PASSPHRASE` AND an image that has openssl (`aes-256-cbc -pbkdf2` branch, NOT exercised: openssl is NOT in postgres:16-alpine and nothing was installed). Choosing such an image (a small custom image, or another base with both `pg_dump` 16 and openssl) is YOUR decision. Until then the operator must either opt in with `BACKUP_ALLOW_UNENCRYPTED=true` (passed through `docker-compose.backup.yml`; a loud warning on every start and every dump) and protect the volume and every off-host copy, or take no backups. A default `up` of the backup service therefore writes nothing: check its logs for the ERROR line.
- Verify (do this regularly, it never touches the live database): `docker compose -f docker-compose.yml -f docker-compose.backup.yml --profile restore-verify run --rm restore-verify`. It starts a throwaway server with no network inside the container, restores the newest dump (or `RESTORE_MANIFEST=<file>`), compares counts with the manifest and prints `PASS`/`FAIL`, exit 0/1. Checks: checksum, `pg_restore`, row counts.
- Off-host copy is YOUR responsibility: copy `kodicia-*` out of the volume on a schedule to storage on another machine, for example mount the volume read-only in a throwaway container (`-v <project>_backup-data:/b:ro`) and copy `/b` out with rsync, scp or your cloud CLI. A backup only on the same host dies with it.
- Restore into production (RTO: minutes for small databases, dominated by `pg_restore` time and your own steps): (1) stop the app (`docker compose stop app`) so nothing writes; (2) keep the broken volume until the end (do not `down -v`); (3) run restore-verify on the dump you will use and wait for PASS; (4) create the target database empty (`dropdb`/`createdb` or a fresh `db` volume); (5) copy the dump into the db container and run `pg_restore --no-owner --no-privileges --exit-on-error -U "$POSTGRES_USER" -d "$POSTGRES_DB" <file>`; (6) start the app: Flyway sees the restored history and applies only newer migrations; (7) check readiness on 8081 and a test payment. Never print or commit the database password; the app's keys (`GATEWAY_CREDENTIALS_KEY`, `JWT_SECRET`) are NOT in the dump and must come from your secrets store, otherwise stored gateway credentials cannot be decrypted.
- Do not run `down -v` on the backup overlay in production: it deletes the backup volume.

**CI (`.github/workflows/ci.yml`).** On push to `main` and pull requests: `test` (Temurin 21, Maven cache, default suite, then the postgres group) and `compose-lint` (`docker compose config -q` for the base, e2e, observability and backup files with dummy values). Limits: never executed on GitHub (written offline, not machine-validated); actions are pinned to major tags, not commit SHAs (replace with full SHAs when you can look them up). No secrets are used; deployment is out of scope.

**Production deployment checklist.**
- Terminate HTTPS at a proxy or load balancer and set `server.forward-headers-strategy` (for example `framework`) so client IPs and https links are right; keep 8081, the database and the observability ports off the public network.
- Secrets in a manager or protected env files, never in git: `DB_PASSWORD`, `GATEWAY_CREDENTIALS_KEY`, `JWT_SECRET`, `GRAFANA_ADMIN_PASSWORD`, `PLATFORM_ADMIN_*` (clear the admin variables after the first start).
- Set `KODICIA_PUBLIC_BASE_URL` (https only; compose does not pass it yet, add it to the app environment).
- Resource limits for each container (memory and CPU) and Prometheus disk sized for 15 days.
- Ship the JSON logs (`KODICIA_LOG_FORMAT=json`, correlate by `requestId`) to your log store; Docker's default json-file driver needs rotation.
- Off-host, tested backups (above) and a calendar reminder to run restore-verify.
- Key rotation reminder: rotate the Payphone endpoint keys and the JWT secret on a schedule and after any suspected leak; rotating `GATEWAY_CREDENTIALS_KEY` needs re-encrypting stored credentials (no tool exists yet).
- Configure a real Alertmanager receiver before relying on alerts.

## Roles and permissions: model (T40a)
Domain layer only (package `com.kodicia.billing.roles`); NO endpoint, interceptor or annotation uses it yet (T40b platform enforcement and APIs, T40c tenant portal). Plan and evidence: `odd/tasks/roles-permissions.md`.
- **Tables (V26)**: `permissions` (one catalog, `scope` PLATFORM or TENANT, unique (code, scope), `active`), `roles` (scope, optional tenant, `is_system`, unique per (scope, tenant, lower(name)) also for global roles through `tenant_key` and `name_key`), `role_permissions` (composite foreign keys + `role_scope = permission_scope`: a role can never hold a permission of another scope, even with raw SQL), `platform_user_roles` (only PLATFORM roles), `user_roles` (only TENANT roles). **V27**: the 8 system role rows (fixed UUIDs, same as `SystemRoles`) and the backfill: every existing platform user is SUPER_ADMIN, every existing tenant user is VIEWER. Migrations are numbered 26 and 27 because 24 and 25 are reserved by another branch (an environment that already ran 26/27 will need `out-of-order` or renumbering when 24/25 arrive).
- **Code is the source**: `PermissionCatalog.defaults()` lists every permission and the rule of each system role; adding a permission is one line. `PermissionCatalogSync` (ApplicationRunner, `@Order(10)`) writes it to the database at startup: idempotent, safe from several instances, never deletes (codes the code drops become `active = false` and come back when re-declared), restores the grants of the 8 system roles exactly (custom roles untouched), one INFO line per change (`Roles sync change: ...`), one WARN with the class name only if the database fails (startup continues). Startup order: Flyway, then the sync, then `PlatformAdminBootstrap` (`@Order(20)`, assigns SUPER_ADMIN to the first admin it creates).
- **Services**: `RoleService` (custom roles: names, scope/tenant rules, permissions of the role's scope only, system roles immutable, no delete while assigned), `RoleAssignmentService` (platform role to a platform user, tenant role to a tenant user: global or own tenant; idempotent), `EffectivePermissionService` (active permission codes of a user, ONE SQL statement however many roles). JDBC repositories on purpose (composite keys, set-based idempotent SQL).
- **Not done yet (T40b/T40c)**: users created through the API get no role; last-SUPER_ADMIN protection; audit rows; HTTP mapping of the role exceptions; enforcement.
- Tests: `roles/*` (schema invariants with raw SQL and the V26/V27 backfill on throwaway databases for H2 and PostgreSQL, the domain and sync tests on the shared `TransactionsTestSupport` context, real-thread sync concurrency). They add no new Spring context.
