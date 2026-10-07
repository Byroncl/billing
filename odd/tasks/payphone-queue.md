# Feature: payphone-queue

Locator: `odd/tasks/payphone-queue.md` · Engram topic: `odd/payphone-queue/tasks` (mirror pending: orchestrator session cannot write to Engram)

## Objective
Respect Payphone's own rate limits without failing customers: when too many payments arrive in a burst, queue them fairly, tell the widget "queued, N people ahead, about X seconds", and never exceed the provider budget. Requested by the user, who also asked about Redis/sockets: NOT needed (see Design).

## Verified facts (official docs, 2026-10-07; re-verify before relying on them)
- Link creation: "puedes realizar hasta 30 solicitudes POST por minuto" (https://docs.payphone.app/links-de-pago and https://docs.payphone.app/api-link).
- Status query (API Sale GET): also limited to 30 calls per minute, with advice to group and space queries (https://docs.payphone.app/api-implementacion). This matters MORE than the link limit: our VERIFY polling and the on-demand check from the result endpoint all spend the same GET budget.
- The docs do NOT say what the limit applies to (token, store, account or IP) nor what is answered when exceeded (no documented HTTP status). Assumption to implement and document: the limit applies per Payphone credentials, which for us means per tenant gateway (`tenant_gateways` row = one token + storeId). A 429 or any unexpected rejection from Payphone is treated as rate limiting.
- The link form is valid 10 minutes after being opened (not related to our queue).
- Payphone's external notification (`NotificacionPago`, only fires on approvals, needs a public HTTPS URL configured in the Payphone account) would remove most GET polling. Out of scope here; listed as follow-up T29 because it is the real fix for the GET budget at scale.

## Dependencies (updated 2026-10-07, order approved by the user: T31, T30, T28, T29)
- T31 (`odd/tasks/gateway-decoupling.md`) first: the budgets below must come from the adapter through `PaymentGatewayAdapter.rateLimits()` (`GatewayRateLimits`), NOT from Payphone-specific classes read by shared code; the queue/limiter code lives in shared transactions code and works for any adapter that declares limits (0 = unlimited keeps today's behavior).
- T30 (`odd/tasks/transaction-history.md`) second: the queue uses the `QUEUED` status and writes the `LINK_QUEUED` / `LINK_CREATED` / `LINK_FAILED` events through the single recorder; "in-flight" states count for limits.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` and the postgres group. Real RED first. Artifacts in English. Do not commit. Never open or print the user's real `.env`, never call the real Payphone, do not run the live smoke test. Do not touch containers.
- No Redis, no new infrastructure, no WebSocket. State lives in PostgreSQL (the source of truth, safe across several app instances through row locks), updates reach the widget through the existing polling of `GET /api/v1/checkout/session/result`.
- Next free migration version.

## Design
- Budgets (properties, defaults below Payphone's 30 for safety): `kodicia.gateways.payphone.links-per-minute=25`, `kodicia.gateways.payphone.status-per-minute=25`, `kodicia.gateways.payphone.max-queue-wait=120s`.
- Table `gateway_rate_state` (one row per tenant gateway, created lazily): `tenant_gateway_id` PK/FK, `next_link_slot TIMESTAMPTZ`, status-query token bucket fields (`status_tokens`, `status_refilled_at`), `version`. Always updated under a short pessimistic row lock (same lock-timeout/503 pattern as `TenantLimitLock`, consistent lock order: tenant lock first, then this row).
- LINK CREATION QUEUE (slot scheduling, no polling loop needed): at pay time, inside the existing DB transaction that creates the PENDING transaction, take the next slot: `slot = max(now, next_link_slot)`, then `next_link_slot = slot + 60s / links-per-minute`. If `slot - now <= 1 s` the link is created immediately exactly as today (synchronous, outside the DB transaction). Otherwise the transaction is stored QUEUED with `link_slot_at = slot`, an outbox job `INITIATE_LINK` is scheduled at `slot`, and the pay answer is 200 `{transactionPublicId, status: "PENDING", phase: "QUEUED", queue: {position, estimatedWaitSeconds}}` with NO `action`. The job creates the link at its slot (same failure handling as today: FAILED + webhook + 502-equivalent state visible through the result endpoint) and stores `payment_url`/`payment_expires_at`; the link TTL starts at creation, not at pay time.
- BACKPRESSURE: if the computed wait would exceed `max-queue-wait` the pay is REFUSED BEFORE creating anything: 503 ProblemDetail with a fixed detail ("The payment provider is busy. Please retry in a few seconds."), `Retry-After` = the wait rounded up (capped), the session stays OPEN so the customer can retry. Document in the widget docs group.
- FAIRNESS/ORDER: strictly by slot (first come, first served per tenant gateway); different tenant gateways do not queue behind each other (tested).
- RESULT ENDPOINT (`GET /session/result`) gains `phase` and `queue`: `phase` is `QUEUED` (waiting for a slot), `AWAITING_PAYMENT` (link ready: `action.url`, as today), `VERIFYING` is NOT needed, and final states keep today's shape. While `QUEUED`, `queue` = `{position, estimatedWaitSeconds}` where `position` = 1 + number of QUEUED transactions of the same tenant gateway with an earlier slot, and `estimatedWaitSeconds` = `ceil(link_slot_at - now)` (>= 0). Computed with one grouped query, no N+1. Fields absent (not null) outside their phase. Nothing else leaks (no counts of other tenants' customers, no ids).
- STATUS QUERY BUDGET: every Payphone GET (VERIFY job and the on-demand check) first takes a token from the per-gateway bucket (`status-per-minute`, refill continuous, burst small, e.g. 5). If no token: the on-demand check is skipped (answer stays PENDING, no error) and the VERIFY job RETRIES after the time needed for the next token (explicit delay, never counts as an attempt failure, deadline unchanged). Order of service when tokens are scarce: oldest transaction first (the VERIFY schedule already runs by job time; add a test with many pending transactions showing the budget is never exceeded in any 60 s window and every transaction is eventually checked before its deadline when load allows). Keep the existing floor/ceiling intervals; the budget only delays.
- PAYPHONE-SIDE REJECTION: HTTP 429, or the documented limit message, on creation or query = transient: the creation job RETRIES with exponential backoff starting at 30 s (the transaction stays QUEUED and the widget estimate is recomputed from the new slot), the query RETRIES after 30 s. It never finalizes the transaction by itself. Log once per window at WARN, no token.
- DB outages and other existing behavior (503, fail-closed filters, outbox) stay as they are.
- Docs: widget group documents `phase`, `queue`, the busy 503; docs tests updated.
- Redis / WebSocket / SSE: explicitly not implemented. Record in the evidence what SSE would change later (server push instead of polling; Redis only if several instances need fan-out).

## Tasks
- [ ] T28 Payphone rate-limit queue: migration, rate state with row locking, slot scheduling at pay time, INITIATE_LINK job, backpressure 503, result endpoint `phase`/`queue`, status-query token bucket, 429 handling, docs, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- Default suite and postgres group green in the REAL tree; no real call to Payphone in any test (fake loopback server with a controllable Clock).
- Tests prove: below the budget behavior is exactly today's (synchronous link, no `queue`); a burst of N pays at one instant yields distinct monotonic slots spaced 60/links-per-minute and never more than `links-per-minute` link creations in any 60 s window; positions and estimates are right and shrink as slots pass; concurrency (many threads) produces no duplicate slot (postgres test with real parallelism); different tenant gateways are independent; backpressure refuses cleanly with Retry-After and creates nothing; the job creates the link at its slot and failure handling matches the synchronous path; widget result shows `phase`/`queue` only in their phase; status budget never exceeded in a 60 s window, on-demand check skipped without error when empty, VERIFY delayed not failed, deadlines still finalize FAILED; a 429 never finalizes; no token in logs/last_error/payloads/responses; all old Payphone and outbox tests unchanged and green.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/outbox/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- src/main/resources/application.properties
- the next free migration under src/main/resources/db/migration/
- src/test/resources/application.properties
- src/test/java/com/kodicia/billing/**
- odd/HANDOFF.md
- odd/tasks/payphone-queue.md

## Progress / evidence
(pending)

## Next step
T29 Payphone external notification endpoint (approvals pushed to us, less GET polling); the widget (shows "Processing...", "Queued: N ahead, about X s", "Complete the payment in the new window").
