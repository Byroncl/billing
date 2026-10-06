# Feature: outbox-charges

Locator: `odd/tasks/outbox-charges.md` · Engram topic: `odd/outbox-charges/tasks` (mirror pending: Engram session registration fails)

## Objective
Today `PayCheckoutSession` commits the PENDING transaction and then calls the gateway adapter OUTSIDE the DB transaction. If the backend dies in between, the transaction stays PENDING forever and nobody resumes it. Agreed with the user: queue the charge work so nothing is lost when the backend falls, first for charges, later for tenant webhooks (T13, separate spec), Redis only if volume ever demands it.
Approach: transactional outbox in PostgreSQL (the source of truth for money). A job row is written in the SAME DB transaction that creates the PENDING transaction; a worker claims jobs with `FOR UPDATE SKIP LOCKED`, retries with exponential backoff, and a reconciler recovers anything stuck.

## Constraints
- Same stack/layering/conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Baseline: the suite after T10/T11 (dev-k reports the number).
- Artifacts in English. Real RED first. Do not commit.
- Schema: `V8__create_outbox_jobs.sql` (V1..V7 frozen; V7 belongs to access-controls).
- Gateways code is read-only here (use `TenantGatewayService.decryptCredentials`). Never put credentials, tokens or hashes in a job payload, in `last_error`, or in logs: the worker decrypts credentials in memory at run time only.
- Redis is explicitly OUT of scope. No new infrastructure dependency (no broker, no Quartz): use Spring `@Scheduled` plus the database.

## Design
Package `com.kodicia.billing.outbox` (generic, reusable by webhooks later) and changes in `transactions`.
- Table `outbox_jobs`: id BIGINT identity PK · type VARCHAR(30) NOT NULL (`CHARGE` now) · aggregate_id BIGINT NOT NULL (the transaction id for CHARGE) · payload JSON NULL (only non-sensitive data) · status VARCHAR(15) NOT NULL: PENDING, PROCESSING, DONE, SKIPPED, DEAD · attempts INTEGER NOT NULL DEFAULT 0 · max_attempts INTEGER NOT NULL · next_attempt_at TIMESTAMPTZ NOT NULL · locked_at TIMESTAMPTZ NULL · last_error VARCHAR(500) NULL (sanitized, no secrets) · created_at, updated_at TIMESTAMPTZ NOT NULL · version BIGINT. UNIQUE (type, aggregate_id) so a job is never duplicated. Index on (status, next_attempt_at).
- `OutboxJobHandler` port: `String type()` and `JobOutcome handle(OutboxJob job)` where outcome is DONE, SKIPPED, or RETRY(reason). Handlers are discovered as Spring beans by type; unknown type -> job DEAD with a clear error.
- `OutboxWorker`: `@Scheduled` poller (fixed delay) that claims up to `batch-size` due jobs (`status = PENDING AND next_attempt_at <= now`, ordered by next_attempt_at, `FOR UPDATE SKIP LOCKED`; H2 2.x and PostgreSQL both support it), marks them PROCESSING with locked_at, then runs each handler OUTSIDE the claim transaction and settles the job in its own transaction (DONE/SKIPPED, or back to PENDING with attempts+1 and the next backoff, or DEAD when attempts reach max_attempts). An unexpected exception counts as RETRY. Multiple instances must not process the same job.
- Backoff: 5s, 30s, 2min, 10min, 1h, 3h, 6h, 12h (index by attempt, last value repeats), `max_attempts` default 8, all configurable.
- Stale locks: PROCESSING jobs whose locked_at is older than `stale-lock-minutes` (default 5) are put back to PENDING by the reconciler (attempts unchanged) and flagged so the handler knows the previous attempt may have reached the gateway ("doubtful").
- Properties (application.properties, all with defaults): `kodicia.outbox.enabled=true`, `kodicia.outbox.poll-interval-ms=2000`, `kodicia.outbox.batch-size=20`, `kodicia.outbox.max-attempts=8`, `kodicia.outbox.stale-lock-minutes=5`, `kodicia.outbox.reconcile-interval-ms=60000`, `kodicia.outbox.reconcile-after-minutes=10`. Test properties set `enabled=false` for the scheduler; tests drive the worker/reconciler/handler methods directly with a controllable `Clock` (a Clock bean already exists in TransactionsConfig).

## Changes to the pay flow (transactions)
- `PayCheckoutSession`/`PaymentService`: in ONE DB transaction create the PENDING transaction, complete the session AND insert the CHARGE job (`aggregate_id` = transaction id, `next_attempt_at` = now). The adapter is NO LONGER called inline. Response stays `{transactionPublicId, status: "PENDING"}` and is now always PENDING. Concurrency rules from T9 stay (double pay -> 410, limits re-checked, etc.).
- `ChargeJobHandler` (type `CHARGE`): load the transaction; if it is no longer PENDING -> DONE (idempotent). Resolve the adapter by gateway code; if none is registered -> SKIPPED (transaction stays PENDING; do not loop). Otherwise decrypt the tenant gateway credentials, build `ChargeRequest` and call the adapter.
  - `ChargeRequest` gains `idempotencyKey` = the transaction's publicId (stable across retries) so the gateway can deduplicate.
  - `PaymentGatewayAdapter` gains `default Optional<ChargeResult> queryStatus(ChargeQuery query)` returning `Optional.empty()` (adapters that can look a charge up override it). `ChargeQuery` carries idempotencyKey and the decrypted credentials with a redacting toString.
  - DOUBTFUL path: when attempts > 0 or the job was recovered from a stale lock, call `queryStatus` first; if it returns a terminal result, apply it WITHOUT charging again; otherwise charge with the same idempotencyKey.
  - Outcomes: explicit APPROVED/DECLINED/FAILED from the adapter are final (apply to the transaction, job DONE, no retry). An adapter exception or a null result is transient -> RETRY. When attempts are exhausted the job is DEAD and the transaction is set to FAILED (reason internal, no leak).
  - Apply results only from PENDING (guard against double application); set `gateway_reference` (truncate to 100 chars as in T9); optimistic lock conflicts -> RETRY.
- `PendingTransactionReconciler`: scheduled; (a) requeues stale PROCESSING jobs, (b) for transactions PENDING for more than `reconcile-after-minutes` that have NO job row at all (legacy rows or a lost job) inserts a CHARGE job; the unique (type, aggregate_id) constraint prevents duplicates and SKIPPED/DONE jobs are never recreated.
- Existing T9 tests that assumed an inline adapter call (PaymentGatewayAdapterTest, parts of CheckoutWidgetApiTest) must be updated to the new async behavior; keep every behavior they protected (limits, 410, 409 disabled gateway, status mapping) by driving the worker/handler in the tests.

## Tasks
- [x] T12 Outbox for charges: V8, outbox package (job, repository, worker, reconciler, handler port), ChargeJobHandler, PayCheckoutSession change, adapter port additions, properties, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green in the REAL tree.
- Real RED before main code.
- Tests prove: job is created atomically with the PENDING transaction (rolling back the pay rolls back the job); worker claims each job once even with two workers racing (simulate with two claims); success/decline/fail mapped; transient error retries with the configured backoff and ends DEAD + transaction FAILED after max_attempts; no adapter -> SKIPPED and transaction stays PENDING; doubtful path calls queryStatus before charging and never charges twice when the status is terminal; idempotencyKey is stable across retries; stale lock recovery; reconciler creates a missing job exactly once; credentials/secrets never appear in payload, last_error or toString; unknown job type -> DEAD.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/outbox/**
- src/main/java/com/kodicia/billing/transactions/**
- src/main/resources/db/migration/V8__create_outbox_jobs.sql
- src/main/resources/application.properties
- src/test/resources/application.properties
- src/test/java/com/kodicia/billing/outbox/**
- src/test/java/com/kodicia/billing/transactions/**
- odd/tasks/outbox-charges.md

## Progress / evidence
### T12 (done, writer dev-k; risk tier HIGH: money + concurrency)
- RED (observed before any T12 main code; `src/main/java/com/kodicia/billing/outbox` did not exist): `./mvnw -B test` -> COMPILATION ERROR, 100 errors (missing OutboxJob/Worker/Service/Repository/Scheduler/JobOutcome/OutboxBackoff, ChargeJobHandler, PendingTransactionReconciler, ChargeQuery, `ChargeRequest.idempotencyKey`, `queryStatus`).
- GREEN: `./mvnw -B test` -> Tests run: 587, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (baseline 523 all kept; +64 new/updated-count; repeated 3 times, stable). Also boots with `-Dkodicia.outbox.enabled=true`.
- Files created: `V8__create_outbox_jobs.sql`; main `outbox/` (OutboxStatus, OutboxJob, JobOutcome, OutboxJobHandler, OutboxBackoff, OutboxProperties, OutboxJobRepository, OutboxService, OutboxWorker, OutboxScheduler, OutboxConfig); `transactions/adapter/ChargeQuery`; `transactions/service/` ChargeJobHandler, PendingTransactionReconciler, ChargeReconcileScheduler. Tests created: outbox/ OutboxBackoffTest, OutboxJobTest, OutboxWorkerTest, MutableClock; transactions/ FakeGatewayAdapter, ChargeJobHandlerTest, PaymentServiceOutboxTest, PendingTransactionReconcilerTest, ChargeCommittedFlowTest.
- Files modified: main `ChargeRequest` (+`idempotencyKey`, before `credentials`), `PaymentGatewayAdapter` (+`default queryStatus`), `PaymentService` (open enqueues the job in the same tx; `settle` replaced by `applyResult` guarded to PENDING + `failIfPending`), `PayCheckoutSession` (no adapter/cipher/registry any more), `TransactionRepository` (+`findPendingWithoutJob`), both `application.properties`. Tests modified: `PaymentGatewayAdapterTest` (new ctor arg + queryStatus/ChargeQuery tests), `CheckoutWidgetApiTest` (async: pay returns PENDING, `worker.runOnce()` drives the job; every protected behavior kept: approved/declined/failed mapping, reference truncation to 100, exception no-leak (now: retried, then FAILED when exhausted), limits 422, 410, 409, tenant isolation, no-adapter stays PENDING), `TransactionsTestSupport` (shared `@Import(FakeGatewayAdapter.Adapters)`, `merchantWithAdapter()`).
- Pay endpoint now: `POST /api/v1/checkout/session/pay` -> 200 `{transactionPublicId, status: "PENDING"}` always; adapter never called inline; 410/409/422 unchanged. The outcome is applied later by the worker (widget needs webhook/endpoint, see Next step).
- V8 `outbox_jobs`: id BIGINT identity PK, type VARCHAR(30), aggregate_id BIGINT, payload JSON NULL, status VARCHAR(15) (CHECK PENDING/PROCESSING/DONE/SKIPPED/DEAD), attempts INT DEFAULT 0, max_attempts INT, next_attempt_at, locked_at NULL, doubtful BOOLEAN DEFAULT FALSE, last_error VARCHAR(500) NULL, created_at, updated_at, version BIGINT DEFAULT 0; UNIQUE(type, aggregate_id); index (status, next_attempt_at).
- Properties (all defaulted): `kodicia.outbox.enabled=true`, `poll-interval-ms=2000`, `batch-size=20`, `max-attempts=8`, `stale-lock-minutes=5`, `reconcile-interval-ms=60000`, `reconcile-after-minutes=10`, plus `backoff=5s,30s,2m,10m,1h,3h,6h,12h`. Test properties: `kodicia.outbox.enabled=false` (no scheduler/@EnableScheduling beans; asserted by a test); tests call `OutboxWorker.runOnce()`, `OutboxService.requeueStale()`, `PendingTransactionReconciler.reconcile()` with a hand-moved `MutableClock`.
- Design notes / deviations:
  1. Added column `doubtful` (spec lists none): the stale-lock flag must survive in the row because attempts stay unchanged on recovery.
  2. `OutboxJobHandler` gained `default onExhausted(job)`, called in the same tx that marks the job DEAD; ChargeJobHandler uses it to set the transaction FAILED (atomic).
  3. `settle` is version-guarded: a slow worker whose lock went stale cannot settle a job that was recovered and re-claimed (returns false).
  4. Credentials are decrypted with `CredentialsCipher.decrypt` (as T9 did, `ChargeRequest.credentials` stays the JSON String) instead of `TenantGatewayService.decryptCredentials` (returns a Map and would change the adapter contract).
  5. Missing transaction or missing tenant gateway -> job SKIPPED; credentials decryption failure, queryStatus exception, null result, adapter exception, optimistic-lock conflict -> RETRY (reasons are fixed strings, never exception messages; the worker keeps only the exception class name for unexpected exceptions). A gateway disabled after the pay is still charged (the customer already committed).
  6. Handler tests run inside the test transaction (worker/handler use default REQUIRED so they join it); real separate-transaction behavior is proven in non-transactional `OutboxWorkerTest` and `ChargeCommittedFlowTest` (adapter `isActualTransactionActive()==false`; pay rollback atomicity).
- H2 vs PostgreSQL: the claim query `ORDER BY next_attempt_at, id LIMIT n FOR UPDATE SKIP LOCKED` runs on H2 2.x (PostgreSQL mode) and a plain-row `FOR UPDATE` lock held by worker A is skipped (not blocked on) by worker B, proven by a threaded test. Caveat verified by a probe: H2 locks ALL candidate rows of an ordered+limited query (not only the first n), so on H2 a concurrent second worker gets an empty batch; exclusivity holds but parallelism is only real on PostgreSQL (which locks just the n returned rows). Needs a PostgreSQL verification pass later.

## Next step
T13 tenant webhooks on the same outbox (HMAC-signed, retries); later the dashboard authentication, PostgreSQL verification, and the widget (it will need a way to learn the payment outcome: webhook to the tenant plus an endpoint decided with the widget).
