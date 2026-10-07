# Feature: transaction-history

Locator: `odd/tasks/transaction-history.md` · Engram topic: `odd/transaction-history/tasks` (mirror pending: Engram saves fail from the writer sessions)

## Objective
Today a transaction has four statuses (`PENDING`, `APPROVED`, `DECLINED`, `FAILED`) and no history. Cancelled, rejected, expired and technical failures collapse into `DECLINED`/`FAILED` and no reason is stored. Approved by the user: finer statuses plus an append-only status history, and admin/merchant views so staff rarely need to open the Payphone portal. Decide now, before any tenant integrates, because statuses are part of the public contract (API, webhooks, reports).

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` and the postgres group. Real RED first. Artifacts in English. Do not stage or commit.
- Next free migration version (V18 expected). Schema valid on H2 and PostgreSQL.
- Never open or print the user's real `.env`, never call the real Payphone, do not touch containers.
- Events must NEVER contain secrets, tokens, credentials, payment URLs, card data or free text from providers: only fixed codes defined in enums.
- The existing guarded-apply semantics stay: results are applied only from non-final states, the tenant webhook is enqueued exactly once in the same DB transaction, optimistic locking stays.

## Status model
Enum `TransactionStatus` becomes: `PENDING`, `QUEUED`, `AWAITING_PAYMENT`, `APPROVED`, `DECLINED`, `CANCELED`, `EXPIRED`, `FAILED`.
- `PENDING`: created, being processed with the provider (the charge job runs, or the link is being created). Initial state of every transaction. (The user's table omitted it; it is needed as the starting state.)
- `QUEUED`: waiting for a slot to create the link. Defined now, emitted only by the queue feature (T28).
- `AWAITING_PAYMENT`: link created, waiting for the customer. Means "link ready", NOT "customer is paying" (providers do not tell when the link is opened).
- Final states: `APPROVED`, `DECLINED` (bank/gateway rejected), `CANCELED` (customer cancelled), `EXPIRED` (our deadline passed without payment), `FAILED` (technical error: link creation failed, attempts exhausted...).
- Allowed transitions (enforce in the domain, one method; illegal transitions are ignored or refused, never applied): PENDING -> QUEUED | AWAITING_PAYMENT | APPROVED | DECLINED | CANCELED | EXPIRED | FAILED; QUEUED -> AWAITING_PAYMENT | FAILED | EXPIRED; AWAITING_PAYMENT -> APPROVED | DECLINED | CANCELED | EXPIRED | FAILED; final states never change.
- Provider mapping: Payphone `statusCode` 3 -> `APPROVED`; 2 -> `CANCELED` (Payphone's documented "Canceled" does not separate customer cancellation from bank rejection, so for Payphone `DECLINED` is not produced until the live test shows a distinguishing field; document this); 1 or unknown -> keep waiting. Our own deadline -> `EXPIRED` (reason `LINK_TTL_ELAPSED`). Link creation failure -> `FAILED` (`LINK_CREATION_FAILED`). SERVER_CHARGE adapters keep their `APPROVED/DECLINED/FAILED` outcomes; exhausted attempts -> `FAILED` (`ATTEMPTS_EXHAUSTED`). Initiation never completed after the TTL -> `EXPIRED` or `FAILED` as the current code decides (keep today's behavior, just with the new names and reasons).
- Data migration: `UPDATE transactions SET status = 'AWAITING_PAYMENT' WHERE status = 'PENDING' AND payment_url IS NOT NULL`. Other existing statuses keep their name. No backfill of events (nothing is deployed); every transaction created from now on gets its `CREATED` event.
- Counting rules, define as constants in one place and use everywhere: "in-flight" = `PENDING`, `QUEUED`, `AWAITING_PAYMENT`. Monthly limits count in-flight + `APPROVED` (a cancelled/expired/declined/failed payment frees its quota). Reports: the existing `pending` bucket in summaries means all in-flight states; ADD `canceled` and `expired` buckets next to approved/declined/failed (count and amount); `approvalRate` stays approved / (approved + declined + failed) (cancellations and expirations are customer behavior and are reported separately); the admin overview "pending older than" and the reconciler consider in-flight states. All existing report fields keep their names; new ones are additive. Update both merchant and admin reports and their tests.
- Webhooks: final states emit `transaction.approved|declined|canceled|expired|failed` (add `canceled` and `expired`); the payload `status` carries the new value; in-flight states emit nothing. Update the docs.
- Merchant API and widget responses: status values extend; list filters accept every value; the widget result `paymentStatus` can be any status (the T15 contract keeps its three fields). Document in Scalar.

## History table
`transaction_events` (append-only): `id` BIGINT identity PK; `transaction_id` BIGINT NOT NULL FK -> transactions(id) (indexed with `occurred_at`); `from_status` VARCHAR(20) NULL; `to_status` VARCHAR(20) NOT NULL; `event_type` VARCHAR(40) NOT NULL (enum: `CREATED`, `LINK_QUEUED`, `LINK_CREATED`, `LINK_FAILED`, `APPROVED`, `DECLINED`, `CANCELED`, `EXPIRED`, `FAILED`); `reason_code` VARCHAR(60) NULL (enum: `PROVIDER_APPROVED`, `PROVIDER_DECLINED`, `PROVIDER_CANCELED`, `LINK_TTL_ELAPSED`, `LINK_CREATION_FAILED`, `ATTEMPTS_EXHAUSTED`, `PROVIDER_UNREACHABLE`, ... keep the set small and documented); `source` VARCHAR(20) NOT NULL (enum: `WIDGET`, `WORKER`, `PROVIDER_QUERY`, `NOTIFICATION`, `SYSTEM`); `provider_status` VARCHAR(40) NULL (the provider's own code, for example Payphone 1/2/3, fixed short values only); `occurred_at` TIMESTAMPTZ NOT NULL.
- Rows are written in the SAME DB transaction as every status change through a single choke point (the domain transition method plus one recorder service), so a status can never change without its event and a rolled-back change leaves no event. Idempotent no-op applications write nothing.
- Append-only is enforced in code: the entity has no setters, the repository exposes only save and read queries, and a test scans the repository for `update`/`delete` queries; the DB cascade on tenant deletion rules stay as today (transactions are never deleted by the API).
- Views: `GET /api/v1/merchant/transactions/{publicId}/events` (API key, scope `transactions:read`, tenant-scoped, 404 for another tenant's id) returns the timeline ordered by `occurred_at` then id, with `fromStatus`, `toStatus`, `eventType`, `reasonCode`, `source`, `providerStatus`, `occurredAt`. Admin (platform token, prefix already protected): `GET /api/v1/admin/transactions` (filters `tenantPublicId`, `status`, `gatewayCode`, `externalId`, `createdFrom`, `createdTo`; page/size/sort like the other modules; constant statement count; items include tenant name and slug, never the payment URL: expose only a boolean `hasPaymentLink`) and `GET /api/v1/admin/transactions/{publicId}` with the same event timeline. No internal ids anywhere. Document all three in Scalar (merchant and admin groups).

## Tasks
- [ ] T30 Finer transaction statuses and append-only history: migration, enum and transitions, event recorder, status/reason mapping in the Payphone and charge paths, counting rules (limits, reports, reconciler, overview), webhooks, merchant events endpoint, admin transaction views, docs, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- Default suite and postgres group green in the REAL tree; existing tests adapted only where a status name or bucket changed, each listed with the reason; no assertion weakened.
- Tests prove: every transition in the table and the refusal of illegal ones (final states immutable); every path writes exactly one event with the right type/reason/source (charge approve/decline/fail, Payphone approve/cancel/expire, link creation failure, attempts exhausted, reconciler, on-demand check); rolled-back transitions leave no event; webhook emitted once per final state including `canceled` and `expired`, never for in-flight; limits count in-flight + approved and a canceled/expired payment frees quota; report buckets (`canceled`, `expired`) and unchanged approval-rate formula; migration moves `PENDING` with a URL to `AWAITING_PAYMENT`; events contain no secrets/URLs (scan the table in a flow test); timeline endpoints: ordering, tenant isolation, 401/403/404 behavior, scope; admin list filters, pagination, constant statement count with 2 vs 20 tenants, no `paymentUrl`/internal ids in any response; docs list the new paths and the new webhook types; postgres variants for the migration, the events table and the admin queries.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/reports/**
- src/main/java/com/kodicia/billing/outbox/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- src/main/java/com/kodicia/billing/configurations/repository/**
- the next free migration under src/main/resources/db/migration/
- src/main/resources/application.properties (only if a property is truly needed)
- src/test/java/com/kodicia/billing/**
- odd/HANDOFF.md
- odd/tasks/transaction-history.md

## Progress / evidence
(pending)

## Next step
T28 Payphone rate-limit queue (emits `QUEUED` and `LINK_QUEUED`, uses the adapter-declared limits); T29 external notification endpoint (source `NOTIFICATION`).
