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
- [x] T19 Idempotency-Key on checkout-session creation
- [x] T20 Pessimistic locking for monthly limits

## Acceptance
- `./mvnw -B test` green in the REAL tree after each task (without Docker), and the `postgres` group green with Docker for T18 and T20.
- Real RED first; PostgreSQL findings listed in the evidence.

## Progress / evidence

### T18 (pending)

### T19 Idempotency-Key (done, not committed)
- RED: tests written first (`IdempotencyKeyApiTest` 18, `IdempotencyKeyConcurrencyTest` 3, `docs/IdempotencyApiDocsTest` 4). `./mvnw -B test` before any T19 main code: BUILD FAILURE, testCompile `cannot find symbol class IdempotencyKeyCleanup` (compile-level RED; no T19 main code existed).
- GREEN: full `./mvnw -B test` in the real tree (no Docker): 990 tests, 0 failures (965 baseline + 25 new). New classes re-run 3 times: 25/25 each (concurrency stable).
- Files: V13 `idempotency_keys` (UNIQUE (tenant_id, idem_key), FKs to tenants and checkout_sessions, index on expires_at); main `transactions/domain/IdempotencyKey` + 3 exceptions (invalid key 400, reused 422, in progress 409), `repository/IdempotencyKeyRepository`, `service/IdempotentCheckoutSessions` (one transaction: lookup, create, insert key), `IdempotencyKeys` (header validation, canonical hash), `IdempotencyProperties`, `IdempotencyKeyCleanup`, `IdempotencyCleanupScheduler`, `usecase/CreateCheckoutSession` (overload with key), `MerchantCheckoutSessionController`, `TransactionsExceptionHandler`, `dto/CreatedCheckoutSessionResponse.asOriginal()`, `docs/ProblemResponsesCustomizer`; `application.properties` main and test.
- API: optional `Idempotency-Key` (1..128 of `[A-Za-z0-9_-]`, else 400). First call 201. Replay (same tenant, key, canonical body, not expired): 201 with the original body, original `token` and `Idempotent-Replayed: true`. Other body: 422. Race with an in-flight first request: 409. No header: unchanged.
- Properties: `kodicia.idempotency.ttl=24h`, `kodicia.idempotency.cleanup-enabled=true` (false in tests), `kodicia.idempotency.cleanup-interval-ms=3600000` (cleanup only runs while scheduling is enabled, i.e. `kodicia.outbox.enabled`).
- Design: canonical hash from parsed values (key order, whitespace and unknown properties ignored; amount compared at scale 2; absent `expiresInSeconds` equals 900; metadata maps key-sorted, arrays ordered, numbers type-sensitive: 1 differs from 1.0). Token stored AES-GCM via `CredentialsCipher` in `token_encrypted`, never logged. Replay does not re-run limits or gateway checks and rebuilds the body from the stored session with status forced to OPEN (the status at creation). An expired, not yet cleaned key is deleted and replaced in the same transaction. A failed creation rolls back the key row with it.
- Race handling: the loser's key insert waits for the winner's commit, then fails with a unique violation (or a lock timeout on H2); it is translated to 409 and the whole loser transaction (including its session) rolls back; nothing runs after the failed statement, so PostgreSQL's aborted-transaction state is harmless. A retry replays.
- Deviation/finding: `CheckoutSessionService.create` now truncates `now` to microseconds, because the first response carried nanoseconds while a replay read back microseconds from the database (identical body required). No existing test changed.
- Not verified: behavior on real PostgreSQL (T18).

### T20 Pessimistic locking for monthly limits (done, not committed)
- Where the limit is enforced (verified in code): `LimitsEnforcer.check` runs at session creation (`CheckoutSessionService.create`) AND at pay (`PaymentService.open`), but it counts PENDING/APPROVED TRANSACTIONS only. A session never consumes quota; the quota is consumed, and the limit can only be broken, when a session is paid. Interpretation: the spec's "N concurrent session creations at the limit" cannot produce `limit` successes at creation (sessions are not counted), so the unbreakable guarantee is tested at pay (exactly `limit` 200s, rest 422, no extra transaction/outbox job), and at creation the tests prove: usage already at the limit gives 422 for every concurrent request and leaves no session/idempotency key; below the limit all creations succeed (documented, not changed: counting sessions would alter the product semantics). The creation check is an early, advisory rejection, but it still takes the lock so its decision is never based on usage another request is about to change.
- RED (tests written first, no T20 main code): `./mvnw -B test -Dtest=MonthlyLimitConcurrencyTest`: 13 run, 9 failures, all behavioural. The race reproduced for real on H2: concurrent pays at count limit 3 committed 5 transactions (expected 3), at amount limit 30.00 committed 5, uneven amounts (limit 25.00) committed 6, creations racing pays committed over the limit; and the 5 lock tests failed because requests did not wait for a held tenant lock (`Expecting value to be false but was true`).
- GREEN: full `./mvnw -B test` (no Docker): 1004 tests, 0 failures (990 baseline + 13 `MonthlyLimitConcurrencyTest` + 1 `TenantLockTimeoutTest`). `MonthlyLimitConcurrencyTest` + `TenantLockTimeoutTest` + `IdempotencyKeyConcurrencyTest` re-run 3 times: 17/17 each.
- Files: main `configurations/repository/TenantLockRepository` (PESSIMISTIC_WRITE query on the limits row; native `select id from tenants where id = :id for update`; both `Propagation.MANDATORY`, bounded by hint `jakarta.persistence.lock.timeout`), `transactions/service/TenantLimitLock` (limits row if present, else tenant row; timeout `kodicia.limits.lock-timeout-ms`, default 10000, no properties file edited), `CheckoutSessionService.create` and `IdempotentCheckoutSessions.createOrReplay` and `PaymentService.open` (lock first), `CheckoutSessionRepository.findTenantIdById`, `TransactionsExceptionHandler` (lock timeout -> 503 ProblemDetail, nothing written). Tests: `MonthlyLimitConcurrencyTest` (13), `TenantLockTimeoutTest` (1). No existing test changed. No migration.
- Lock design: ONE row per tenant, taken as the first statement of the DB transaction (create; idempotent create; pay), released at commit/rollback. Order: lock row, then idempotency key lookup/insert, then session/transaction inserts. Pay reads the session's tenant id as a plain scalar, locks, and only then loads the session entity, so a waiting payment sees committed state (a double pay of one session now gets 410 instead of relying on the unique violation). Gateway/HTTP calls never run inside it (charging is the async outbox job; creation makes no external call). Different tenants lock different rows: proven by a thread holding tenant A's limits row inside an open transaction while tenant B (limits row) create+pay and tenant C (no limits row, tenant row lock) pay finish within 10 s and A's create stays blocked until release.
- Idempotent path: `createOrReplay` takes the tenant lock before the key lookup (inner `create` re-acquires as a no-op), so same-key racers now serialize and the loser replays instead of getting 409; the unique-constraint 409 remains as a fallback (existing test with an uncommitted raw key row still passes). A replay also briefly takes the lock.
- Deviation/caveat: tenant-row lock uses `FOR UPDATE` (Hibernate/H2); on PostgreSQL that conflicts with FOR KEY SHARE taken by FK inserts of the same tenant, which is only relevant for tenants with no limits row and is short. PostgreSQL behaviour (lock timeout hint, FOR UPDATE semantics, real parallelism) is NOT verified: T18 does not exist yet, so no `postgres` variants were written.

## Next step
Admin reports across tenants; then refresh tokens, roles, CORS for the dashboard origin; the real gateway adapters (the user); widget; front.
