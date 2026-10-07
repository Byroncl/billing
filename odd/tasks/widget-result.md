# Feature: widget-result

Locator: `odd/tasks/widget-result.md` · Engram topic: `odd/widget-result/tasks` (mirror pending: orchestrator session cannot write to Engram)

## Objective
After `POST /api/v1/checkout/session/pay` the transaction is PENDING and the session becomes COMPLETED; `CheckoutTokenFilter` then answers 410 for that session, so the browser widget cannot learn the outcome. Add a read-only result endpoint the widget can poll. The tenant's signed webhook stays the source of truth; this endpoint is only for the customer-facing screen.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Baseline: 767 tests green. Real RED first. Artifacts in English. Do not commit (the orchestrator commits).
- Schema: `V10__checkout_session_completed_at.sql` (V1..V9 frozen): `ALTER TABLE checkout_sessions ADD COLUMN completed_at TIMESTAMPTZ NULL`. `PaymentService` sets it in the same DB transaction that completes the session. Rows without it (none exist in production) are treated as past the window.
- Security stays tight: the result endpoint must not widen what a leaked token can do beyond showing the status of the one payment it already paid.

## Design
- New endpoint `GET /api/v1/checkout/session/result` (header `X-Checkout-Token`, same Origin rules and CORS as the other widget endpoints; the preflight already allows GET).
- Response 200: `{ "sessionStatus": "OPEN" | "COMPLETED", "paymentStatus": null | "PENDING" | "APPROVED" | "DECLINED" | "FAILED", "completedAt": null | "<ISO-8601>" }`. Nothing else: no amount, no metadata, no externalId, no tenant data, no gateway reference, no numeric ids.
- `CheckoutTokenFilter` rules for this ONE path+method only: a COMPLETED session is accepted for `kodicia.checkout.result-window` (default 30 minutes, configurable) after `completed_at`; after that, 410 as today. An OPEN session is accepted (paymentStatus null). EXPIRED (open past expires_at) and CANCELLED stay 410. Every other widget endpoint keeps today's behavior: COMPLETED -> 410 (so a completed token still cannot read the session details or pay again).
- Matching must use the same normalized-path logic the filters already use (no bypass by case, `//`, `..`, `;params`, percent-encoding); add tests for those variants.
- Docs: annotate the endpoint (`@Tag`, `@Operation`) so it appears in the `widget` group of the Scalar docs; the docs tests that list widget paths must be updated.
- Polling guidance for the widget (document in the endpoint description): poll every 2 seconds, stop after about 60 seconds and show "processing", the webhook decides. No rate limiting in this task (record it as a known gap in the evidence).

## Tasks
- [x] T15 Widget result endpoint: V10, completed_at set on pay, filter exception for the result endpoint, endpoint + use case, docs annotations, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green in the REAL tree (baseline 767).
- Tests prove: result before pay (OPEN, paymentStatus null); after pay PENDING; reflects APPROVED/DECLINED/FAILED after the worker runs; works within the window and is 410 after it (controllable Clock); the other widget endpoints still answer 410 for a COMPLETED session (GET session and POST pay); expired/cancelled -> 410; wrong/missing token -> 401; foreign Origin -> 403 and allowed origin gets ACAO; path-variant bypass attempts do not widen access to other endpoints; the response body contains only the three fields; docs list the new path in the widget group only.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/auth/**
- src/main/java/com/kodicia/billing/transactions/**
- src/main/resources/db/migration/V10__checkout_session_completed_at.sql
- src/main/resources/application.properties
- src/test/resources/application.properties
- src/test/java/com/kodicia/billing/auth/**
- src/test/java/com/kodicia/billing/transactions/**
- src/test/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/docs/**
- odd/tasks/widget-result.md

## Progress / evidence
T15 done (delegated writer; not committed, the orchestrator commits).

- RED (before any T15 main code): `./mvnw -B test` failed at testCompile: new `CheckoutTokenFilter(lookup, policy, Duration, Clock)` constructor, 6-arg `CheckoutSessionAccess`, `CheckoutSession.getCompletedAt()/complete(Instant)` did not exist.
- GREEN: `./mvnw -B test` in the real tree: 809 tests, 0 failures (767 baseline + 42 new: 22 `CheckoutResultApiTest`, 19 `CheckoutResultAccessTest`, 1 `ApiDocsTest`; `ApiDocsTest.pathsLiveInExactlyTheirGroup` expectation extended with the new widget path).
- Files: V10 migration; `CheckoutSession` (completedAt, `complete(Instant)`, `complete()` kept), `PaymentService` (completes with the injected clock), `CheckoutSessionAccess` (+completedAt, 5-arg constructor kept, `isCompletedWithin`), `CheckoutSessionLookupAdapter`, `CheckoutTokenFilter` (`stateAllows`), `RequestPaths.isExactly`, `AuthFilterConfig`, `GetCheckoutResult`, `CheckoutResultResponse`, `TransactionRepository.findByCheckoutSessionId`, `CheckoutWidgetController`, both `application.properties`.
- API: `GET /api/v1/checkout/session/result` -> 200 `{sessionStatus, paymentStatus, completedAt}`; OPEN: `OPEN,null,null`; COMPLETED in window: `COMPLETED, PENDING|APPROVED|DECLINED|FAILED, <ISO-8601>`; 401 missing/invalid token; 403 foreign origin (same CORS rules: Vary: Origin, ACAO only for allowed origins); 410 expired, cancelled, completed past the window or with NULL completed_at.
- Property: `kodicia.checkout.result-window` (Duration, default `30m`, repeated in the test properties; `0` disables the exception). V10: `ALTER TABLE checkout_sessions ADD COLUMN completed_at TIMESTAMP WITH TIME ZONE NULL` (no backfill).
- Deviations/notes: the exception matches via `RequestPaths.isExactly`, stricter than the filter normalization (case-sensitive, no `//`, no trailing slash, no `.`/`..` segments; only `;params` and one percent-decoding are tolerated, as Spring MVC does), so variants get 410 for a completed session. Method must be exactly `GET` (HEAD/OPTIONS/POST/PUT -> 410). Window end is exclusive. A COMPLETED session ignores `expires_at`. MockMvc `get(String)` collapses `//`, so raw-URI tests use `get(URI)`.
- Known gap: no rate limiting on the result endpoint (as specified).

## Next step
The widget project itself (sibling folder), consuming `GET /api/v1/checkout/session`, `POST /api/v1/checkout/session/pay` and this result endpoint.
