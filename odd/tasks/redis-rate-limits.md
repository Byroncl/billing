# Feature: redis-rate-limits

Locator: `odd/tasks/redis-rate-limits.md` · Engram topic: `odd/redis-rate-limits/tasks` (mirror pending: written by a delegated writer without Engram session registration)

## Objective
Rate limits shared across application instances, backed by Redis (decision of the user, overriding the earlier "Redis only if volume demands it" note, for rate limits only). The transactional outbox stays in PostgreSQL. Today every instance keeps its own in-memory token buckets, so N instances grant N times the configured rate.

## Constraints
- Same semantics, same 429 + `Retry-After` behaviour as the in-memory limiter. Default store stays `memory` (default test profile, local dev). No Flyway migration. English artifacts.
- Local work only: no push, no merge. The tenant portal files are not edited (`TenantRateLimitFilter` lives in the `ratelimit` package, only its constructor type changes).

## Inventory (every limiter)
All limiting goes through `RateLimiterRegistry` (in-memory `TokenBucket`s keyed `bucket:hashedSubject`), used by three filters:
- `RateLimitFilter` (order 5): buckets `ip`, `login-ip`, `merchant-key`, `merchant-create-session`, `merchant-invalid-ip` (check-only, charged late with `charge`), `widget-token`, `widget-ip`, `webhook-key`, `webhook-ip`.
- `AdminRateLimitFilter` (order 12): `admin-user`. This is also the only admin limit; the admin redelivery limit (5 per 24 h) is NOT a bucket, it is derived from the outbox job payload in PostgreSQL, so it is already shared.
- `TenantRateLimitFilter` (order 15): `tenant-user` (the tenant portal per-user limit).
- `LoginLockout` is database backed (PostgreSQL `login_attempts`), already shared across instances: untouched.
- `RateLimitSweeper`, `RateLimitStats`/`InMemoryRateLimitStats` and `RateLimitMeters` stay per instance (the counters are per instance on purpose: Prometheus sums them).

## Design
- Port `RateLimiter` (`acquire(charge, check)`, `charge(probe)`, `refund(probe)`); `RateLimiterRegistry` is the in-memory adapter (unchanged behaviour, it only `implements RateLimiter`); `RedisRateLimiter` is the Redis adapter. The three filters depend on the port.
- Selection: `kodicia.ratelimit.store=memory|redis` (default `memory`). Redis settings: `kodicia.ratelimit.redis.url`, `.password`, `.command-timeout`, `.connect-timeout`, `.backoff`, `.key-prefix`.
- Algorithm: one Lua script call per `acquire` (Redis runs scripts atomically), same token bucket and same all-or-none rule as the registry, in micro-units (one token = 60 000 000 units, refill `perMinute` units per microsecond) so every value stays an exact integer below 2^53 even for the maximum accepted capacity (1 000 000). Time comes from Redis `TIME`, so every instance agrees regardless of its own clock. Buckets are hashes (`u` units, `t` last refill micros) under `kodicia:rl:<bucket>:<hashedSubject>` with a TTL equal to the time to refill from empty (a full bucket carries no state, exactly like the sweeper). Subjects are the same pepper-hashed values as in memory: no clear key, address or e-mail ever reaches Redis.
- The Lua script is invoked with `EVALSHA` and reloaded on `NOSCRIPT` (a Redis restart or flush).
- Dependency: `io.lettuce:lettuce-core` alone (version managed by the Spring Boot BOM). `spring-boot-starter-data-redis` would add Spring Data Redis, templates, repositories and auto-configuration that this feature does not use; the limiter needs one shared connection and one script call.

## Failure policy
Redis is an availability dependency of the limiter, never of the API. Redis errors (connection refused, timeout, `NOSCRIPT` that cannot be reloaded, malformed answer) never reach the caller as an exception and never take the API down.
- Default for EVERY family: `local`: the request is decided by the in-process `RateLimiterRegistry` (degraded: each instance enforces its own limit again, i.e. the pre-Redis behaviour). Why: the limits protect against abuse and overload, not against correctness; failing open entirely would remove the protection exactly when the system is least healthy, failing closed would turn a cache outage into a full API outage.
- Optional `closed` per bucket family (`kodicia.ratelimit.redis.failure-policy.<bucket>=closed`): while Redis is unavailable that family answers 429 with `Retry-After` equal to the backoff. Meant for operators who prefer refusing login attempts over accepting them with weaker limits (`login-ip`); not recommended for the API families.
- Circuit breaker: after an error the limiter stays degraded for `kodicia.ratelimit.redis.backoff` (default 5 s) without calling Redis, then tries again with the next request. A dead Redis therefore costs at most one command timeout (default 100 ms) per backoff window, not per request.
- Observability: `kodicia_ratelimit_redis_errors_total`, `kodicia_ratelimit_redis_fallbacks_total{policy}`, gauge `kodicia_ratelimit_redis_degraded` (1 while the circuit is open), and at most one WARN line per minute with the exception class only (never a message: it could carry the host or a key).
- Redis can also lose data (restart without persistence): buckets then start full, a one-time burst of at most one burst per subject. Accepted: counters are ephemeral by design.

## Tasks
- [x] T1 Port `RateLimiter`, `RateLimiterRegistry` implements it, filters depend on the port; config `store` property (work unit 1: refactor, no behaviour change; existing tests untouched and green)
- [x] T2 `RedisRateLimiter`: Lua script, Lettuce executor, failure policy, circuit breaker, metrics, unit tests with a stubbed executor (work unit 2)
- [x] T3 Testcontainers Redis integration test in the `postgres` group: shared counter across two limiter instances, TTL expiry, refund, check-only buckets, unreachable Redis falls back without exceptions (work unit 2)
- [x] T4 Compose: `redis` service (password, no published port, healthcheck) + app env; `docker compose config -q`; docs in `odd/HANDOFF.md` (work unit 3)

## Suggested work units (commits)
1. `refactor(ratelimit): put the limiter behind a RateLimiter port` (T1)
2. `feat(ratelimit): add a Redis-backed shared rate limiter` (T2 + T3 + dependency + properties)
3. `feat(ops): add Redis to the compose stack and document the shared limiter` (T4 + HANDOFF)

## Acceptance
- Default `./mvnw -B test` and `./mvnw -B test -Dgroups=postgres -DexcludedGroups=` green; RED observed before GREEN.

## Progress / evidence
All four tasks done by a delegated writer (route: delegated; trigger: 2+ non-trivial files). NOT committed (commit permission is pending confirmation by the user in the orchestrating session); the suggested work units above map to the files below.

- Inventory result: only `RateLimiterRegistry` held per-instance buckets (three filters). Provider budgets (`StatusBudget`), the link queue and the admin redelivery limit are database backed; `LoginLockout` is database backed; the other `ConcurrentHashMap`s in `src/main` are log de-duplication, not limiters.
- RED: after writing `RedisRateLimiterTest`/`RedisRateLimitPropertiesTest`, `test-compile` failed with "package ...RedisRateLimitProperties does not exist" / "cannot find symbol" (no main code existed). The refactor (T1) has no meaningful RED (no behaviour change); the existing `RateLimitFilterTest` (33), `TenantRateLimitFilterTest` (9), `AdminRateLimitFilterTest` (8) and `RateLimitConfigTest` (9) passed untouched afterwards, plus the new `RateLimiterRegistryContractTest` (9).
- GREEN: `RedisRateLimiterTest` 14, `RedisRateLimitPropertiesTest` 4, `RateLimitStoreConfigTest` 7. `PgRedisRateLimiterTest` (Testcontainers `redis:7.4.11-alpine`) 19 tests; its first run found one wrong assertion of the test itself (the refill of a 1 000 000/min bucket is 16 666 tokens/s, not negligible), fixed by using a 1/min rate for the precision check.
- Default suite `./mvnw -B test`: Tests run: 2910, Failures: 0, Errors: 0, Skipped: 1 (2876 baseline + 34 new).
- Postgres group `./mvnw -B test -Dgroups=postgres -DexcludedGroups=`: Tests run: 1159, Failures: 0, Errors: 0, Skipped: 0 (1140 baseline + 19 new).
- Compose: `docker compose -f docker-compose.yml -f docker-compose.redis.yml config -q` OK with dummy env; fails with a clear message without `REDIS_PASSWORD`; the base file alone still validates without it. The overlay's `redis-server` command and healthcheck were exercised on a throwaway container (`kodicia-redistest-compose`, removed): authenticated `PONG`, `NOAUTH` without a password, `maxmemory-policy volatile-ttl`. The user's stack on 5433/8080 was not touched; the e2e harness was not used.

### Decisions
- Overlay instead of editing the base compose service list: `REDIS_PASSWORD:?` in the base file would break `docker compose up` of the user's existing stack. The overlay follows the repo pattern (backup, observability); the default store stays `memory` everywhere, including the e2e compose.
- `RateLimitProperties` is untouched (its canonical constructor is used by existing tests); the Redis settings are a separate `RedisRateLimitProperties` (`kodicia.ratelimit.redis.*`) and the store is read from `kodicia.ratelimit.store` with a startup check of its value.
- Metrics are exposed by `RedisRateLimitMeters` (a `MeterBinder` like `RateLimitMeters`) reading the live `RedisRateLimiter`; nothing is registered in memory mode.

## Next step
Commit the three work units after the user confirms commit permission; then an independent verification, and optionally a real two-JVM check behind a load balancer (not done).
