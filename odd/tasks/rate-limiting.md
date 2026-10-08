# Feature: rate-limiting

Locator: `odd/tasks/rate-limiting.md` · Engram topic: `odd/rate-limiting/tasks`

## Objective
Protect the public surfaces from abuse (password guessing, key brute force, session or polling floods, notification spam) without hindering development: the user postponed this while testing heavily and now asked for it. Limits are configurable, generous by default, and can be switched off with one property.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` and the postgres group, run separately. Real RED first (typed tests written and RUN red before implementing). Artifacts in English. Do not stage or commit.
- No new dependencies and NO Redis: in-memory token buckets per application instance plus one durable table for login failures. State in the spec/HANDOFF that with N instances the effective in-memory limits are N times larger and that Redis would make them global (not built).
- Never open the user's real `.env`, never call real Payphone, do not touch containers, no downloads or installs.
- The default test suite must not be slowed or broken: tests run with `kodicia.ratelimit.enabled=false` in `src/test/resources/application.properties` and dedicated tests switch it on with tiny limits through `@TestPropertySource`.
- Next free migration version.

## Design
- Package `com.kodicia.billing.ratelimit`: a `TokenBucket` (integer math, injectable `Clock`, thread-safe, capacity = burst, refill per minute), a `RateLimiterRegistry` (ConcurrentHashMap keyed by a bucket name + subject; idle buckets evicted by a scheduled sweep and a hard cap on the map size so an attacker cannot exhaust memory with unique keys; when the cap is reached the oldest idle entries go first and the request is still evaluated), and servlet filters registered like the existing ones (FilterRegistrationBean in a config class, not @Component) so WebMvc slice tests keep working.
- Client address = `request.getRemoteAddr()` ONLY. `X-Forwarded-For` and similar are never parsed by hand (spoofable); behind a proxy the deployment sets `server.forward-headers-strategy` (already documented for allowedIps). Add a test that a spoofed `X-Forwarded-For` does not change the bucket.
- Subjects are never stored in clear in the database: any persisted subject is a SHA-256 hash with a server-side pepper taken from existing key material is NOT allowed (do not reuse `JWT_SECRET`/`GATEWAY_CREDENTIALS_KEY`); use a separate `kodicia.ratelimit.pepper` property (base64, optional; when unset derive nothing secret: use plain SHA-256 and document the tradeoff) and the in-memory keys are hashed too so heap dumps do not show emails or keys.
- Limits (properties under `kodicia.ratelimit.*`, all per minute unless stated, per application instance, defaults generous; the writer may adjust numbers but must justify them in the evidence):
  - `enabled` (default true).
  - Coarse per-IP bucket on every non-health request: 600/min.
  - Login endpoints (`/api/v1/auth/**`): per IP 20/min; PLUS durable lockout (below).
  - Merchant API (`/api/v1/merchant/**`): per API key (bucket key = hash of the `X-API-Key` header, evaluated BEFORE any database lookup so a flood of invalid keys cannot hammer the database; an extra per-IP bucket of 60/min applies to requests whose key is not valid) 600/min with burst 100; `POST .../checkout-sessions` 120/min per key.
  - Widget API (`/api/v1/checkout/**`): per session token (hash of `X-Checkout-Token`) 120/min (the widget polls every 2 s = 30/min, leave generous room), per IP 300/min; the CORS preflight is not limited per token (no token) but counts in the per-IP bucket.
  - Payphone notification endpoint (`/api/v1/webhooks/**`): per endpoint key 120/min and per IP 300/min.
  - Admin API (`/api/v1/tenants|gateways|platform-users|admin/**`): per platform user (token subject, after authentication) 600/min; unauthenticated attempts count in the per-IP bucket.
  - Never limited: `/actuator/health/**`, docs paths, static content.
- Response when exceeded: HTTP 429 `application/problem+json` with the fixed detail "Too many requests. Please retry later." and `Retry-After` (whole seconds, at least 1, capped at 3600), written through the existing `ProblemResponses` helper; no per-subject information in the body; never 401 for a limited request. The limiter itself never causes a 5xx: if it fails internally it logs once per minute (class name only, no subject) and lets the request through (fail open), EXCEPT the login lockout check, which fails closed with the standard 503.
- Durable login lockout (new table `login_attempts`): `id`, `kind` (`PLATFORM`/`TENANT`), `subject_hash` (hash of the lower-cased trimmed email), `ip_hash`, `failures` (int), `first_failure_at`, `last_failure_at`, `locked_until` (nullable), `version`; UNIQUE (`kind`, `subject_hash`, `ip_hash`). Policy (properties): 5 failures inside a 15-minute window lock THAT (account, IP) pair for 15 minutes, doubling on repeated lockouts up to 1 hour (the writer defines how repeat lockouts are remembered and cleaned); success clears the pair; locking a pair and not the whole account prevents an attacker from locking legitimate users out from other addresses. While a pair is locked the answer is the SAME generic 401 as any bad credential (do not reveal the lock or the existence of the account) with NO BCrypt skipped (still run the dummy verification to keep timing equal) and the attempt does not extend the lock beyond its end; the per-IP login bucket answers 429. A scheduled cleanup removes rows older than 24 hours (property, same scheduling style as the outbox; off in tests). All of this applies to both login adapters (platform and tenant) through the shared `LoginService`, without touching the `users` or `platform_users` tables.
- Observability hooks: a small `RateLimitStats` (counters per bucket name: allowed, limited) exposed through an interface so the observability task can wire metrics later; unit-tested.
- Docs: document 429 and `Retry-After` on every affected operation via `ProblemResponsesCustomizer` (merchant, widget, auth, admin, webhooks groups), explain the limits in the Scalar descriptions, update docs tests. HANDOFF: properties table, the N-instances note, proxy note, how to disable (`KODICIA_RATELIMIT_ENABLED=false`).

## Tasks
- [x] T36 Rate limiting and login lockout: token bucket, registry with eviction, filters per surface, 429 mapping, durable login failures with pair lockout and cleanup, properties, docs, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- Default suite and postgres group green in the REAL tree; the new tests prove: bucket math with a controllable Clock (burst, refill, boundary at exactly one token) and thread safety (many threads never grant more than capacity); eviction and the hard cap (unique-key flood keeps memory bounded); each surface limited per its subject (merchant key before DB lookup: assert NO database access happens for a limited request; widget token; notification key; admin user; login IP) and untouched surfaces never limited; 429 body/headers exact and identical for every surface, Retry-After correct; `enabled=false` removes every limit; spoofed `X-Forwarded-For` ignored; preflight counts only per IP; login lockout: 5 failures lock only that (email, IP) pair, the same email from another IP still works, generic 401 during the lock (identical body and headers to a normal bad credential), no BCrypt skipped (count verification calls), success clears, lock ends on time, doubling and cap, cleanup removes old rows, no clear email or IP anywhere in the table or logs; limiter internal failure fails open (and the lockout check fails closed with 503); docs list 429 where expected; postgres variants for the lockout table, uniqueness and concurrent failures from many threads (counts exact).
- The existing E2E harness scenarios must still pass: the writer runs `dev-tools/e2e` up/seed/run-e2e/down with the e2e project only (the harness env must set generous limits or disable the limiter so the queue scenario's burst is not limited, and a NEW e2e scenario proves a real 429 with a tiny limit configured for that scenario or a second tenant key).

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/ratelimit/**
- src/main/java/com/kodicia/billing/auth/** (filter registration and ordering only)
- src/main/java/com/kodicia/billing/login/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- src/main/resources/application.properties
- src/test/resources/application.properties
- the next free migration under src/main/resources/db/migration/
- src/test/java/com/kodicia/billing/**
- dev-tools/e2e/** and docker-compose.e2e.yml (limiter settings and the new scenario only)
- odd/HANDOFF.md
- odd/tasks/rate-limiting.md

## Progress / evidence
T36 was split: T36a (in-memory limiting) and T36b (durable login lockout, cleanup job, e2e harness and scenario 8); both are done and `- [x] T36` is checked.

### T36a evidence
**Route:** delegated writer (one writer; 2+ non-trivial files). Test-first, no existing test touched.

**RED.** (1) Compile level: tests only, no main classes: `./mvnw -o -B test-compile` = BUILD FAILURE, 100 javac errors (the javac cap), all `cannot find symbol` / `package ... does not exist` for `RateLimiterRegistry`, `InMemoryRateLimitStats`, `AdminRateLimitFilter`, `RequestSurfaces`, `FailOpenReporter`, `SubjectHasher`, `RateLimitFilter`, `RateLimitProperties`, `TokenBucket`, `RateLimitSweeper`. (2) Behavioural, after a declarative scaffold (signatures, filters registered but passing everything through, properties without defaults resolution, no-op stats): the 22 new test classes = 233 tests, 188 failures, 0 errors, 45 passing vacuously (ordering, disabled and wiring checks that the scaffold satisfies). Failures were assertion failures (`expected: 429`, wrong counts, missing 429 docs), not infrastructure. A first scaffold run showed 8 context errors: component scanning also finds NESTED `@Configuration` classes on their own, so the sweeper config must repeat the master switch (fixed before the recorded run).

**GREEN.** Same 233 tests: 0 failures, 0 errors. Default suite `./mvnw -o -B test`: 2061 tests (1828 + 233), 0 failures, 1 skipped (the opt-in live Payphone test). Postgres group `./mvnw -o -B test -Dgroups=postgres -DexcludedGroups=`: 684 tests, 0 failures, no fork death (no Pg subclasses needed: nothing here touches the database except the no-DB-access proof on H2). Architecture guards untouched and green.

**Files.** main: `ratelimit/{TokenBucket,SubjectHasher,RateLimitStats,InMemoryRateLimitStats,RateLimitBuckets,RateLimitProperties,RateLimiterRegistry,RequestSurfaces,FailOpenReporter,TooManyRequests,AbstractRateLimitFilter,RateLimitFilter,AdminRateLimitFilter,RateLimitSweeper,RateLimitConfig}.java`; `auth/RequestPaths.java` (visibility only: the class and `isUnder`/`isUnderOrPrefixedBy` became `public`, no behaviour change); `docs/ProblemResponsesCustomizer.java` (429 + Retry-After), `docs/OpenApiConfig.java` (rate-limit paragraph per group); `application.properties` main (documented defaults) and test (`kodicia.ratelimit.enabled=false`); `odd/HANDOFF.md`. tests (all new): `ratelimit/*Test` (TokenBucket, RateLimiterRegistry, SubjectHasher, InMemoryRateLimitStats, FailOpenReporter, RateLimitProperties, RequestSurfaces, RateLimitConfig, RateLimitFilter, AdminRateLimitFilter, RateLimitSweeper, RateLimitHttp, RateLimitFilterOrder, RateLimitDisabled, RateLimitNoDatabaseAccess, RateLimitFailOpenHttp, RateLimitSweepScheduler, RateLimitTestDefaults + `RateLimitIntegrationTestBase`), `auth/RateLimitPrefixesMatchAuthFiltersTest`, `docs/RateLimitApiDocsTest`. No `AuthFilterConfig` change was needed: the limiter registers its own filters at orders on either side.

**Bucket math.** One token = 60 000 000 000 units; refill = `perMinute` units per elapsed nanosecond, so no fraction is ever lost; level capped at capacity (= burst), elapsed time capped at the time to fill (no overflow, max rate/burst 1 000 000); wait = ceil(missing units / perMinute) ns. Exactly one token elapsed grants one request, one nanosecond less is refused with a wait of 1 ns. A clock that goes backwards re-anchors and credits nothing. Operations are `synchronized` per bucket (32 threads x 1000 attempts never exceed capacity).

**Registry.** Key `bucket ":" base64url(first 16 bytes of SHA-256 or HMAC-SHA256(pepper) of the subject)` (22 chars). Multi-bucket: consume one by one, refund the ones taken when another is empty (consume-all-or-none); check-only buckets are peeked, never consumed or created. Idle = full again (lossless): the scheduled sweep (default 30 s) drops them. Hard cap `max-buckets` (default 50 000, about 12 MB): at the cap a batch of 10% is evicted (full buckets first, then least recently used), under a lock, then the current request is evaluated against its new bucket; size may exceed the cap only by the number of simultaneous in-flight requests. Retry-After = longest wait among the empty buckets, rounded up, 1..3600.

**Filter order (before -> after).**

| Filter | Before | After |
|---|---|---|
| `RateLimitFilter` (pre-auth, all surfaces) | n/a | 5 |
| `PlatformAuthenticationFilter` | 8 | 8 |
| `CheckoutCorsPreflightFilter` | 9 | 9 |
| `ApiKeyAuthenticationFilter` | 10 | 10 |
| `CheckoutTokenFilter` | 11 | 11 |
| `AdminRateLimitFilter` (per user, after auth) | n/a | 12 |

**Surfaces and defaults (per minute, burst = per-minute unless stated).** `ip` 600 on every non-exempt request (about 10 req/s per address: far above a dashboard or a merchant server, far below a scan); `login-ip` 20 (spec; both login endpoints); `merchant-key` 600 burst 100 (spec; a server can send 10/s sustained, 100 at once); `merchant-create-session` 120 per key (2/s); `merchant-invalid-ip` 60 (one per second of wrong keys per address); `widget-token` 120 (the widget polls 30/min: 4x headroom); `widget-ip` 300 (several customers behind one NAT); `webhook-key` 120 and `webhook-ip` 300 (Payphone notifies once per payment); `admin-user` 600. Never limited: `/actuator/**`, `/v3/api-docs/**`, `/scalar/**`; no other static content is served. Numbers are the spec's; none changed. Anything under `/api/v1` matching no surface (and every other path) counts in `ip`.

**429.** `HTTP/1.1 429`, `Content-Type: application/problem+json;charset=UTF-8`, `Retry-After: 1`, body `{"type":"about:blank","title":"Too Many Requests","status":429,"detail":"Too many requests. Please retry later.","instance":"/api/v1/auth/platform/login"}` (the `instance` of `/api/v1/webhooks/**` is the bare prefix: the path holds the secret endpoint key). Same fields and the same header set on every surface (tested). CORS decision: widget 429s (and malformed-path ones) echo a single well-formed `Origin` and add `Access-Control-Expose-Headers: Retry-After` (no credentials; the preflight filter already echoes any well-formed origin, and without it the browser would hide the 429 and its delay); other surfaces get no CORS header. Fail open: any exception in the limiter (registry, hasher, late charge) lets the request through and logs one line per minute, class name only (tested with a throwing registry and hasher; a failure of the chain itself is never swallowed).

**Deviations / decisions.** `RequestPaths` made public (not just a constant) because the limiter must reuse the exact matchers; the webhook key is the segment after the provider, so no Payphone-specific code is added to shared packages (`ProviderIsolationArchitectureTest` green); the pepper is validated when the hasher is built (not while binding) so a bad value is never printed by a binding error; `merchant-invalid-ip` is pre-checked, so a valid key from an address that exhausted it also gets 429 until it refills (documented in HANDOFF); malformed percent escapes are limited as merchant AND widget (every auth filter protects them), otherwise a bad escape plus random keys would bypass the buckets.

**Extension points for T36b.** Add a bucket-name constant to `RateLimitBuckets`, build a `RateLimiterRegistry.Probe` with a `SubjectHasher` hash and call `RateLimiterRegistry.acquire`; `login-ip` already guards `/api/v1/auth/**`; `TooManyRequests.write` is the shared 429 writer; `RateLimitStats` is the metrics hook.

### T36b evidence
**Route:** one delegated writer (2+ non-trivial files). Test-first with recorded RED runs.

**RED.** (1) Compile level, tests only: `./mvnw -o -B test-compile` = BUILD FAILURE, 63 errors, all `cannot find symbol` (`LoginAttempt`, `LoginLockout`, `LockoutProperties`, `LoginAttemptRepository`, `LoginAttemptCleanup`, `LoginAttemptCleanupScheduler`, `RateLimitBuckets.LOGIN_LOCKOUT`, `LOGIN_LOCKOUT_STARTED`). (2) Behavioural, after a declarative scaffold (V22 DDL, `LockoutProperties`, entity/repository/lockout shells that do nothing, `LoginService` ignoring the lockout): 59 new tests, 38 failures + 5 errors, 16 passing vacuously (migration, properties and "switch off" checks that a scaffold satisfies). Failures were real assertion failures (no row, no lock, 401 vs expected, counts), not infrastructure.

**GREEN.** Same 59 new tests: 0 failures. Default suite `./mvnw -o -B test`: 2120 tests (2061 + 59), 0 failures, 1 skipped (the opt-in live Payphone test). Postgres group `./mvnw -o -B test -Dgroups=postgres -DexcludedGroups=`: 705 tests (684 + 21 new), 0 failures, no fork death.

**Files.** main: `ratelimit/{LockoutProperties,LoginAttempt,LoginAttemptRepository,LoginLockout,LoginAttemptCleanup,LoginAttemptCleanupScheduler,LoginLockoutConfig}.java`, `RateLimitBuckets` (two constants), `login/{LoginService,LoginController,LoginAdapter,PlatformUserLoginAdapter,TenantUserLoginAdapter}.java`, `docs/OpenApiConfig.java` (auth paragraph), `db/migration/V22__login_attempts.sql`, both `application.properties`. tests (new): `ratelimit/{LoginAttemptPolicyTest,LockoutPropertiesTest,LoginLockoutContextBase,LoginLockoutHttpTest,LoginLockoutConcurrencyTest,LoginLockoutBucketTest,LoginLockoutFailClosedTest,LoginLockoutFailureHandlingTest,LoginLockoutOffByOwnSwitchTest,LoginLockoutOffByMasterSwitchTest,LoginLockoutSwitchesBase,LoginLockoutOnByDefaultTest,LoginAttemptCleanupTest,LoginAttemptCleanupSchedulerTest,LoginAttemptsV22MigrationTest,LoginAttemptsV22MigrationH2Test}`, `docs/LoginLockoutApiDocsTest`, `postgres/{PgLoginLockoutHttpTest,PgLoginLockoutConcurrencyTest,PgLoginAttemptsV22MigrationTest}`. Existing test touched: `postgres/PgSchemaTest` only (forced: migration count 21 to 22 and version list). `LoginAdaptersTest`, `LoginFlowTest` untouched and green (the adapters keep a 2-argument `authenticate` as a default method, `LoginService` keeps its 2-argument constructor and 3-argument `login`).

**V22.** `login_attempts(id BIGINT identity PK, kind VARCHAR(16) NOT NULL, subject_hash VARCHAR(64) NOT NULL, ip_hash VARCHAR(64) NOT NULL, failures INT NOT NULL, first_failure_at TIMESTAMPTZ, last_failure_at TIMESTAMPTZ NOT NULL, locked_until TIMESTAMPTZ, lockouts INT NOT NULL DEFAULT 0, last_lockout_at TIMESTAMPTZ, version BIGINT NOT NULL DEFAULT 0, UNIQUE (kind, subject_hash, ip_hash))` and `INDEX (last_failure_at)`. One deviation from the spec text: `last_failure_at` is NOT NULL (the lazily created row stores its creation instant, so the clean-up never meets a null).

**Policy.**

| Rule | Behaviour |
|---|---|
| Threshold | `max-failures` (5) failures inside one `window` (15 m, counted from the first failure of the window; at exactly the window end the counter restarts) lock the pair |
| Lock length | `min(duration (15 m) x 2^lockouts, max-duration (1 h))`: 15, 30, 60, 60 ... |
| The failing request | the 5th failure is itself an ordinary generic 401; `failures` restarts at 0 and `lockouts` increments |
| While locked | any attempt (even the correct password) gets the same generic 401; nothing is recorded, the lock is never extended, `last_login_at` is not touched; the lock ends exactly at `locked_until` |
| Success | deletes the pair row (a success with no row writes nothing) |
| Remembered | `lockouts` + `last_lockout_at`; forgotten (reset to 0) on the next failure when the last lock is at least `retention` (24 h) old |
| Clean-up | deletes rows whose `last_failure_at` AND `locked_until` are older than `retention`; scheduled by `kodicia.ratelimit.lockout.cleanup-*`, off in tests |
| Active when | `kodicia.ratelimit.enabled` AND `kodicia.ratelimit.lockout.enabled` |

**Remote address and flow.** `LoginController` takes `HttpServletRequest` and passes `getRemoteAddr()` explicitly to `LoginService.login(kind, email, password, remoteAddress)`; nothing parses a forwarded header. `LoginService`: read the pair without locking, ALWAYS run the adapter verification (with `recordLogin=false` while locked), then answer, record or clear. Keys are `SubjectHasher` hashes of `lockout:email:<trimmed lower-case>` and `lockout:ip:<address>`.

**Race safety.** Failure recording = own short transaction: JPQL `PESSIMISTIC_WRITE` with the `kodicia.limits.lock-timeout-ms` hint; row created by `INSERT ... ON CONFLICT DO NOTHING` then the locking select (like `gateway_rate_state`); the policy runs on the locked row so a late failure of a pair that got locked meanwhile is ignored. The plain read is a scalar query (never caches an entity). Real threads on H2 AND PostgreSQL (`LoginLockoutConcurrencyTest`, `PgLoginLockoutConcurrencyTest`): 16 threads failing for one pair end with one row, `lockouts=1`, `failures=0`, version 5 (five recorded failures, none lost) and one `login-lockout-started`; 4 threads count exactly 4; 16 distinct pairs create 16 rows; a held pair row never blocks another pair or the lock-free read; a held row answers 503 within the bounded wait for a failing AND a succeeding login and nothing is recorded.

**Fail closed.** Connection failures and lock timeouts are rethrown unchanged (existing resolver: standard 503 with `Retry-After: 5`; lock timeout: the existing "account busy" 503); any other error becomes a `DataAccessResourceFailureException` (same 503) logged at most once a minute with the class name only. The transaction boundary is inside that guard (a failing commit is covered). Tested over HTTP with a throwing lockout (read, record, clear, lock timeout) and at unit level with a mocked repository.

**Proofs.** Identical 401: status, body and every header except `Date` compared for bad password, unknown e-mail, locked+correct, locked+wrong, locked unknown e-mail, both adapters. No BCrypt skipped: a counting `PasswordEncoder` sees exactly 1 `matches` for unlocked wrong, unlocked unknown, unlocked over-72-bytes, and the same four cases locked. No clear data: `login_attempts` rows hold 22-character hashes only, text columns are exactly `kind, subject_hash, ip_hash`, and a root appender at ALL levels shows no e-mail or address in anything the application logs or in any line that mentions the new table (third-party TRACE loggers that dump the pre-existing login request and users rows are kept off, see deviations).

**Context cache finding (pre-existing fragility, not caused by the lockout code).** With 9 more distinct Spring contexts the suite evicted its first context and `OutboxDeferralTest` failed ("Check constraint invalid ck_outbox_jobs_status ... database has been closed"): H2 2.4.240 caches the CHECK `IN (...)` evaluation with the session that first used it, so closing that session breaks later inserts. Reproducible without any lockout code with `-Dspring.test.context.cache.maxSize=1` and `OutboxOutageTest` + `OutboxDeferralTest`. Mitigation: the lockout tests share ONE context (`LoginLockoutContextBase`), the bucket test reuses `RateLimitIntegrationTestBase`, the master-switch test the default context: 3 new contexts instead of 9. Any future batch of new contexts can bring it back.

**e2e (real stack, project kodicia-e2e only).** `up.sh`, `seed.sh`, `run-e2e.sh`: 8 PASS, 0 FAIL (40.6 s); a second `run-e2e.sh` right after: 8 PASS (41.9 s); `down.sh`: 0 containers, networks and volumes left. NO limiter setting was changed in `docker-compose.e2e.yml`: the stack runs the DEFAULT limits and scenarios 1-7 (burst of five pays, polling, the admin logins) were never limited, although the application sees one address (the Docker bridge) for the whole harness. Scenario 8 (throwaway platform user, random password never printed): five wrong logins identical 401, the correct password while locked is the same 401 byte for byte (status, body, all headers but Date), then a real 429 on the 20th login attempt of the minute (`application/problem+json`, fixed detail, `Retry-After: 3`, no e-mail or address). The driver retries its admin login once after a 429 (waits Retry-After, cap 70 s); in the two runs the budget had already refilled, so that retry path was not exercised live.

**Deviations / decisions.** `last_failure_at NOT NULL`; `LoginAdapter.authenticate` gained a `recordLogin` flag (default method keeps the old signature) so a locked correct password does not touch `last_login_at`; `kodicia.ratelimit.lockout.*` is its own properties record (the T36a record is untouched); the lockout counters are `login-lockout` / `login-lockout-started` and are not in `RateLimitBuckets.ALL`; the privacy log scan excludes third-party TRACE dumps of pre-existing login data.

## Next step
T37 encryption key rotation, T38 support tools, T39 observability (consumes RateLimitStats), T40 roles and permissions, T35 refunds.
