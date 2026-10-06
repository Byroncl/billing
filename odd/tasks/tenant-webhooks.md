# Feature: tenant-webhooks

Locator: `odd/tasks/tenant-webhooks.md` · Engram topic: `odd/tenant-webhooks/tasks` (mirror pending: Engram session registration fails)

## Objective
The pay endpoint now answers PENDING and the real outcome is applied later by the outbox worker (T12). Tenants must learn the final result: Kodicia POSTs a signed webhook to the tenant's `webhookUrl` (already stored in tenant settings) when a transaction reaches a final state. Built on the same outbox (job type `WEBHOOK`), so retries and crash recovery come for free.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Baseline: 587 tests green. Real RED first. Artifacts in English. Do not commit (the orchestrator commits).
- Schema: `V9__tenant_webhooks.sql` (V1..V8 frozen). No new dependencies: use the JDK `java.net.http.HttpClient` behind a port so tests use a fake.
- The signing secret and decrypted values never appear in logs, job payloads, `last_error`, responses (except the one-time reveal), or toString.

## Design
- Events: `transaction.approved`, `transaction.declined`, `transaction.failed`, emitted when a transaction becomes APPROVED, DECLINED or FAILED (including FAILED after the charge job is exhausted). PENDING emits nothing.
- Enqueue: in the SAME DB transaction that applies the final status (ChargeJobHandler / PaymentService apply path), insert an outbox job `WEBHOOK` with `aggregate_id` = transaction id (unique (type, aggregate_id) guarantees one webhook per transaction). The payload stores only non-sensitive data needed to build the body, or nothing (rebuild from the transaction at send time; preferred).
- Body (JSON): `{ "id": "<event uuid, stable across retries>", "type": "transaction.approved", "createdAt": "<ISO-8601>", "data": { "transactionId": "<publicId>", "externalId": "...", "amount": "10.50", "currency": "USD", "status": "APPROVED", "gatewayCode": "...", "gatewayReference": "...", "metadata": { ... } } }`. Never numeric ids, never credentials.
- Signing: per-tenant secret. Header `Kodicia-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of "<t>.<raw body>" with the secret>`, plus `Kodicia-Event-Id: <event uuid>`, `Content-Type: application/json`, `User-Agent: Kodicia-Webhooks/1`. The timestamp is the send time of each attempt (receivers can reject stale ones); the event id is stable so receivers can deduplicate.
- Secret management: new column `webhook_secret_encrypted` on `tenant_settings` (AES-GCM through the existing credentials cipher, same pattern as gateways). Endpoint `POST /api/v1/tenants/{tenantPublicId}/settings/webhook-secret` generates (or rotates) the secret and returns it ONCE: `{ "secret": "whsec_...", "createdAt": ... }`; settings GET/PUT never return it, only a boolean `webhookSecretConfigured`. No secret configured => webhook jobs are SKIPPED (never sent unsigned). No `webhookUrl` => SKIPPED.
- Delivery (`WebhookJobHandler`, type `WEBHOOK`): load the transaction + tenant settings; POST with connect timeout 3 s and total request timeout 5 s, NO redirects followed, response body ignored. 2xx => DONE. Any other status, timeout, connection error => RETRY (reuse the outbox backoff; max attempts from outbox properties, configurable separately via `kodicia.webhooks.max-attempts`, default 8). Exhausted => DEAD (no effect on the transaction). `last_error` holds only a fixed reason (`HTTP_503`, `TIMEOUT`, `CONNECTION_ERROR`, `BLOCKED_ADDRESS`), never the response body or URL.
- SSRF protection (mandatory): at send time resolve the host and refuse (outcome RETRY with `BLOCKED_ADDRESS`, eventually DEAD) any address that is loopback, link-local, site-local/private (10/8, 172.16/12, 192.168/16, fc00::/7), unspecified, multicast, or the cloud metadata address 169.254.169.254; connect to the resolved address that was validated (do not re-resolve) to avoid DNS rebinding; `https` only (already enforced when saving the URL). Make the resolver injectable so tests do not need real DNS. Allow an explicit property `kodicia.webhooks.allow-private-addresses=false` (default false) only for local development.
- The existing `PendingTransactionReconciler` does not need to create webhook jobs, but a transaction already in a final state without a WEBHOOK job (e.g. created before this feature) should NOT be back-filled.

## Tasks
- [x] T13 Tenant webhooks: V9, secret endpoint, WebhookJobHandler + sender port, SSRF guard, enqueue on final status, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green in the REAL tree (baseline 587).
- Tests prove: job enqueued atomically with the final status (and not for PENDING); one webhook per transaction; body shape without internal ids/credentials; signature verifies with an independent HMAC computation over `t.body`; event id stable across retries while `t` changes; secret returned once and never again; no secret or no URL => SKIPPED; 2xx DONE, 4xx/5xx/timeout RETRY with backoff, exhausted DEAD without touching the transaction; redirects not followed; every blocked address class is refused (loopback, private ranges, link-local, metadata, IPv6 equivalents) and the validated address is the one connected to; `last_error` and logs leak nothing.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/configurations/**
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/outbox/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- src/main/resources/db/migration/V9__tenant_webhooks.sql
- src/main/resources/application.properties
- src/test/resources/application.properties
- src/test/java/com/kodicia/billing/configurations/**
- src/test/java/com/kodicia/billing/transactions/**
- src/test/java/com/kodicia/billing/outbox/**
- odd/tasks/tenant-webhooks.md

## Progress / evidence
T13 done (delegated writer; risk tier HIGH: SSRF, signing, secrets). Not committed (the orchestrator commits).

- RED: all T13 tests were written first; `./mvnw -B test` then failed at test-compile (`COMPILATION ERROR`, ~197 "cannot find symbol" lines for the missing `transactions.webhook.*` classes, `TenantSettings.rotateWebhookSecret`, `WebhookSecretResponse`, ...). No T13 main code existed at that point.
- GREEN: `./mvnw -B test` in the real tree: Tests run: 755, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (587 baseline + 168 new).
- New tests: `transactions/webhook/{WebhookSignerTest,AddressPolicyTest,WebhookTargetTest,PinnedHttpsWebhookSenderTest}`, `transactions/{WebhookEnqueueTest,WebhookJobHandlerTest,WebhookCommittedFlowTest,FakeWebhookInfra}`, `configurations/controller/WebhookSecretFlowTest`, `configurations/domain/WebhookSecretTest`.
- Existing tests changed: `TransactionsTestSupport` (imports `FakeWebhookInfra.Fakes`: fake DNS and fake HTTPS port as @Primary beans, plus a `webhookSettings` helper; every transactions Spring test is now network-proof); `CheckoutWidgetApiTest.declinedAndFailedResultsAreMapped` (asserted that ALL outbox jobs were DONE; each final status now also queues a WEBHOOK job, so it now filters CHARGE jobs and asserts exactly 2, all DONE: the protected "explicit gateway outcomes are final, not retried" behavior is intact).
- Main files: `V9__tenant_webhooks.sql`; `configurations/{domain/TenantSettings, dto/TenantSettingsResponse, dto/WebhookSecretResponse, usecase/RotateWebhookSecret, controller/WebhookSecretController}`; `outbox/OutboxService` (enqueue overload with per-type maxAttempts); `transactions/service/{PaymentService, TransactionsConfig}`; new package `transactions/webhook/` (WebhookJobHandler, WebhookEnqueuer, WebhookEvent, WebhookSigner, AddressPolicy, WebhookTarget, InvalidWebhookUrlException, HostResolver, SystemHostResolver, WebhookSender, PinnedHttpsWebhookSender, SocketConnector, TlsSocketConnector, WebhookRequest, WebhookSendResult, WebhookProperties); `application.properties`.
- Schema V9: only `ALTER TABLE tenant_settings ADD COLUMN webhook_secret_encrypted VARCHAR(500)` (nullable; no new table).
- API: `POST /api/v1/tenants/{tenantPublicId}/settings/webhook-secret` -> 200 `{ "secret": "whsec_<43 base64url chars>", "createdAt": "<instant>" }` with `Cache-Control: no-store`; generates on first call, rotates (replaces) on later calls; 404 unknown tenant; 400 malformed id; 405 other methods. `GET/PUT .../settings` gain `webhookSecretConfigured` (boolean) and never return the secret or ciphertext; PUT never clears the secret.
- Behavior: enqueue happens in `PaymentService.applyResult` (so also `failIfPending` after charge exhaustion), same DB transaction as the status change, payload `{eventId, type, createdAt}` only, max attempts `kodicia.webhooks.max-attempts`. Handler rebuilds the body from the transaction at send time. Outcomes: no tx / not final / no URL / no secret / unacceptable stored URL => SKIPPED; 2xx DONE; other status => RETRY `HTTP_<n>`; `TIMEOUT`, `CONNECTION_ERROR`, `BLOCKED_ADDRESS`, `SECRET_UNAVAILABLE`; exhausted => DEAD, `onExhausted` is a no-op (transaction untouched).
- SSRF: host resolved once per attempt through the `HostResolver` port; the whole answer is refused if ANY address is blocked (loopback, unspecified, RFC1918, CGNAT, link-local incl. 169.254.169.254, site-local, ULA fc00::/7, multicast, reserved/documentation/benchmark ranges, plus IPv4-mapped, IPv4-compatible, NAT64 64:ff9b::/96 and 6to4 embeddings of blocked IPv4); connection goes to the validated `InetAddress` (pinning) with the original host as Host header and TLS SNI/certificate name; up to 3 validated addresses tried only on connection errors; redirects never followed; one 5 s total deadline; only the status line is read (cap 8192 bytes); the body is never read.
- Properties (defaults): `kodicia.webhooks.max-attempts=8`, `connect-timeout=3s`, `request-timeout=5s`, `max-response-bytes=8192`, `allow-private-addresses=false` (development only). Retry delays reuse `kodicia.outbox.backoff`.
- Deviations / choices: (1) No JDK `HttpClient`: it always re-resolves the host, which makes pinning impossible; delivery uses a hand-written HTTP/1.1 POST over a TLS `SSLSocket` (JDK only, no new dependency) behind the `WebhookSender` port, with the TLS connector injectable (`SocketConnector`). (2) Secret endpoint answers 200 (not 201): rotation does not create an addressable resource. (3) `createdAt` of the secret response is the generation instant, not persisted (spec adds only `webhook_secret_encrypted`). (4) Any port 1-65535 is accepted (spec silent); safety comes from the address guard. (5) Extra fixed reason `SECRET_UNAVAILABLE` (undecryptable stored secret). (6) Unacceptable stored URL is SKIPPED (it can never become valid), while an unresolvable host is retried. (7) `PaymentService` constructor gained a `WebhookEnqueuer` parameter (no test constructed it directly). (8) `GlobalExceptionHandler` needed no change.
- Caveats: the real TLS connector (`TlsSocketConnector`) is not exercised by tests (no real network, no test certificate); its wire logic is covered through the injected `SocketConnector`. H2 vs PostgreSQL: the V9 DDL is plain `ALTER TABLE ... ADD COLUMN`, valid on both; payload JSON column behavior is the existing V8 one.

## Next step
T14 Scalar API docs (spec ready in odd/tasks/api-docs-scalar.md), then dashboard authentication, PostgreSQL verification, and the widget (it can show "processing" and rely on the tenant's webhook for the final result).
