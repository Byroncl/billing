# Feature: hardening

Locator: `odd/tasks/hardening.md` · Engram topic: `odd/hardening/tasks` (mirror pending: orchestrator session cannot write to Engram)

## Objective
Close the known backend gaps, in this order. Rate limiting is explicitly excluded (the user is testing heavily). All three tasks are for the single writer dev-k, one after the other, after platform-auth (T17).

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Real RED first. Artifacts in English. Do not commit. One migration per task with the NEXT FREE version number.
- The default `./mvnw -B test` must keep working WITHOUT Docker.

## T18 Verify against real PostgreSQL (Testcontainers)
Everything so far ran on H2. Docker is available on this machine (do NOT touch, stop or reuse any existing container: other projects run here; Testcontainers starts its own throwaway containers on random ports).
- Add `org.testcontainers:postgresql` and `org.testcontainers:junit-jupiter` (test scope, versions managed by the Spring Boot BOM if possible) and use `@ServiceConnection` or an equivalent. Image: `postgres:16-alpine` (pin the tag).
- PostgreSQL tests are tagged `postgres` and EXCLUDED by default; run them with a documented command (for example `./mvnw -B test -Dgroups=postgres -DexcludedGroups=`; the writer verifies the exact flags work and documents them in `odd/HANDOFF.md`, which this task may edit).
- Real-PostgreSQL tests (Flyway runs ALL migrations on an empty PostgreSQL with `ddl-auto=validate`): migrations apply cleanly and Hibernate validation passes; `metadata` JSON round trip on checkout sessions and transactions; outbox `FOR UPDATE SKIP LOCKED` with two workers claiming concurrently get DISJOINT non-empty batches (the H2 caveat: here parallelism is real); reports day/month bucketing in `America/Guayaquil` if the reports service exists; the concurrency tests of T20 once they exist; unique constraints and cascade deletes behave as on H2.
- Anything that fails on PostgreSQL but passes on H2 is a real bug: fix it in main code and keep the H2 test green, and list each finding (what, why, fix) in the evidence. Do not paper over differences by changing assertions.
- Allowed edit surfaces: pom.xml (test-scope testcontainers only, plus surefire group config), src/main/** only for fixes of real PostgreSQL findings, src/test/** (new `postgres` tests), odd/HANDOFF.md, odd/tasks/hardening.md.

## T19 Idempotency on checkout-session creation
- Optional header `Idempotency-Key` (1..128 chars of `[A-Za-z0-9_-]`) on `POST /api/v1/merchant/checkout-sessions`. Table `idempotency_keys` (id, tenant_id FK, idem_key, request_hash (SHA-256 of a canonical form of the body), checkout_session_id FK, token_encrypted, created_at, expires_at; UNIQUE (tenant_id, idem_key)).
- Same tenant + same key + same body within 24 h (`kodicia.idempotency.ttl`): return the ORIGINAL session response with the same status code (201), including the original `token`: since only the token hash is stored, keep the token AES-GCM encrypted (existing credentials cipher) in `token_encrypted` for the retention window and return it on replay; never log it. Mark replays with the response header `Idempotent-Replayed: true`.
- Same key with a DIFFERENT body -> 422 ProblemDetail. Same key while the first request is still being processed (race) -> 409 ProblemDetail; use the DB unique constraint to arbitrate and make the loser retry-safe.
- No header: behavior unchanged (current `externalId` semantics stay: not unique).
- Expired keys are removed by a scheduled cleanup (same scheduling style as the outbox; property to disable it in tests).
- Document the header in the Scalar merchant group; update docs tests.
- Tests: replay returns identical body and same token; different body 422; concurrent requests with one key create exactly ONE session; tenant isolation (same key, different tenants, independent); expiry; cleanup; no token in logs; header validation.
- Allowed edit surfaces: src/main/java/com/kodicia/billing/transactions/**, src/main/java/com/kodicia/billing/docs/**, new migration, application.properties (main and test), src/test/java/com/kodicia/billing/transactions/**, src/test/java/com/kodicia/billing/docs/**, odd/tasks/hardening.md.

## T20 Serialize monthly-limit checks
Two simultaneous requests from different sessions can both pass `LimitsEnforcer` and together exceed a monthly limit.
- Serialize the check-and-insert per tenant with a pessimistic row lock (`SELECT ... FOR UPDATE` on the tenant's limits row, or on the tenant row when no limits row exists) taken at the start of the DB transaction that creates the checkout session and of the one that opens the transaction on pay (`PaymentService.open`), released at commit. Keep the lock short: no external calls inside it.
- Lock order must be consistent to avoid deadlocks (always the same row first); add a test with concurrent requests for different tenants to show they do not block each other.
- Tests (H2 and, once T18 exists, PostgreSQL `postgres` tests): N concurrent session creations at the monthly count limit produce exactly `limit` successes and the rest 422; same for the monthly amount limit and for pay; a rejected request leaves no row behind.
- Allowed edit surfaces: src/main/java/com/kodicia/billing/transactions/**, src/main/java/com/kodicia/billing/configurations/repository/**, src/test/java/com/kodicia/billing/transactions/**, src/test/java/com/kodicia/billing/configurations/**, odd/tasks/hardening.md.

## Tasks
- [ ] T18 PostgreSQL verification with Testcontainers
- [ ] T19 Idempotency-Key on checkout-session creation
- [ ] T20 Pessimistic locking for monthly limits

## Acceptance
- `./mvnw -B test` green in the REAL tree after each task (without Docker), and the `postgres` group green with Docker for T18 and T20.
- Real RED first; PostgreSQL findings listed in the evidence.

## Progress / evidence
(pending)

## Next step
Admin reports across tenants; then refresh tokens, roles, CORS for the dashboard origin; the real gateway adapters (the user); widget; front.
