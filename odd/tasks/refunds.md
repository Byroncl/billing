# Feature: refunds

Locator: `odd/tasks/refunds.md` · Engram topic: `odd/refunds/tasks` (mirror pending: Engram saves fail from the writer sessions)

## Objective
Let a tenant reverse or refund an approved payment through the provider, with a full audit trail, without adding a status to the transaction. Requested direction from the user: "transacciones, reembolsos y demas" and per-provider capabilities. UPDATE 2026-10-08: the user approved building this NOW ("puedes hacerlo, crear la parte de reembolsos y que tenga una capa de adapters para que pueda adaptarse a cualquier pasarela de pago"): it no longer waits for his live Payphone test. Everything is built and tested against the fake Payphone only; the Payphone reversal behavior stays UNVERIFIED (document it in the evidence and HANDOFF) until he runs the live check.

## Preconditions (do not start before these)
- T30 (history) and T32 (capabilities) are done and committed (they are). T37 (key rotation), the merge of the observability/support branch (T39, T38: provides `admin_audit_log`) and T40 (roles and permissions: this task registers the permissions `refunds:read` and `refunds:write` for BOTH scopes and uses `@RequiresPermission`) must be done and committed first.
- The writer must NOT call the real Payphone.
- Product decisions with defaults (the user was not asked; they follow the defaults and are recorded in HANDOFF so he can change them): (a) a COMPLETED refund subtracts its amount from the tenant's monthly AMOUNT usage but does not give back the monthly COUNT; (b) refunds may be requested by the tenant's API key (new scope `refunds:write`, read scope `refunds:read`, absent from existing keys), by tenant portal users holding the TENANT permission `refunds:write`, and by platform staff holding the PLATFORM permission `refunds:write`; never by the widget; (c) the adapter layer is generic: any adapter that declares the `REVERSAL` capability (T32) and implements `reverse(...)` can be plugged in with no change to shared code, proven by a second fake provider with different rules (partial refunds allowed, no same-day limit).

## Verified provider facts (Payphone, official docs 2026-10-07; re-verify before implementing)
- `API Reverse` (https://docs.payphone.app/api-reverse): `POST https://pay.payphonetodoesposible.com/api/Reverse` (body `{id}`: Payphone's transaction id) or `POST .../api/Reverse/Client` (body `{clientId}`: the merchant's client transaction id, for us the short `gateway_client_ref`); bearer token must be the SAME token that created the transaction; success answer is the boolean `true`, failures `{message, errorCode}` (example 20: invalid identifier). Time window: "el reverso solo puede ser solicitado el mismo dia de la transaccion, hasta las 20:00 horas EC". Partial reversals are NOT mentioned (treat as unsupported until proven). Refunds after the window are not offered by this API (outside our system: manual in the provider portal).
- `API Cancel` (https://docs.payphone.app/cancelar-solicitud) applies only to API Sale requests (first 5 minutes), NOT to payment links: not part of this task.
- Therefore the generic concept is a REVERSAL capability with parameters (`partial`, `sameDayOnly`, `cutoffLocalTime`, `zone`) declared by the adapter (T32); other providers may allow partial refunds later.

## Design
- Domain: `refunds` table: `id` identity PK, `public_id` UUID unique, `transaction_id` FK, `amount` NUMERIC(12,2) > 0, `status` (`REQUESTED`, `PROCESSING`, `COMPLETED`, `FAILED`), `reason_code` (enum chosen by the requester: `CUSTOMER_REQUEST`, `DUPLICATE`, `FRAUD`, `OTHER`; no free text from requesters in v1), `failure_code` (fixed enum: `NOT_SUPPORTED`, `WINDOW_CLOSED`, `PROVIDER_REJECTED`, `PROVIDER_UNREACHABLE`, `ATTEMPTS_EXHAUSTED`), `requested_by_kind` (`API_KEY`/`PLATFORM_USER`) and `requested_by_id`, optional idempotency key per requester (reuse the T26 semantics: unique per API key), `created_at`, `updated_at`, `version`. `transactions` gets `refunded_amount` NUMERIC(12,2) NOT NULL DEFAULT 0 maintained in the same DB transaction as the refund's completion; invariant `0 <= refunded_amount <= amount`, enforced by a CHECK and by a per-transaction pessimistic lock (same lock-timeout 503 pattern as the tenant lock) so concurrent refunds cannot exceed the amount.
- The transaction status does NOT change (it stays `APPROVED`); responses expose `refundedAmount` and `refundableAmount`. Refund history uses the T30 `transaction_events` table with new event types (`REFUND_REQUESTED`, `REFUND_COMPLETED`, `REFUND_FAILED`) and fixed reason codes, status columns equal to the unchanged transaction status.
- Port: `default ReversalResult reverse(ReversalRequest)` on `PaymentGatewayAdapter`, only callable when the effective capabilities of the tenant gateway include `REVERSAL` (central guard from T32). For `partial` amounts the service refuses before calling the provider unless the capability says `partial: true`; for `sameDayOnly` it computes the cutoff in the capability's zone and refuses with `WINDOW_CLOSED` (409 ProblemDetail, no provider call) when late. Payphone implements it with `/api/Reverse/Client` using the stored short ref and the tenant's decrypted token, outside any DB transaction; 429/5xx/timeouts are transient.
- Async execution through the outbox (job type `REFUND`): the API call records `REQUESTED`, enqueues the job in the same DB transaction and answers 202 with the refund resource; the worker moves it to `PROCESSING`, calls the provider, and settles `COMPLETED`/`FAILED`. Retries with backoff until the cutoff; after the cutoff or attempts exhausted -> `FAILED` with the right code. Results applied only from non-final states, once, with the webhook enqueued in the same DB transaction.
- Webhooks: `refund.completed` and `refund.failed` (payload: refund publicId, transaction publicId, amount, currency, status, failureCode; never internal ids or secrets).
- Limits: apply default (a) above through the single "usage" computation used by `LimitsEnforcer` and the reports (`limits-usage`, `limits-alerts`, summaries show refunded amounts as a separate additive field, existing fields unchanged).
- API: merchant (`API key`, new scopes `refunds:create` and `refunds:read`): `POST /api/v1/merchant/transactions/{publicId}/refunds` (body `amount` optional = full remaining, `reasonCode`; header `Idempotency-Key`), `GET /api/v1/merchant/transactions/{publicId}/refunds`, `GET /api/v1/merchant/refunds/{publicId}`. Admin (platform token): `GET /api/v1/admin/refunds` (filters tenant, status, dates; constant statement count) and `GET /api/v1/admin/refunds/{publicId}`; platform staff may also create a refund for a tenant (`POST /api/v1/admin/transactions/{publicId}/refunds`) with `requested_by_kind=PLATFORM_USER`. Tenant isolation everywhere; no payment URLs, tokens or provider raw bodies in any response or event.
- Errors (ProblemDetail, fixed texts): 404 unknown/other tenant; 409 transaction not APPROVED, window closed, amount exceeds refundable, capability missing, duplicate in-flight refund for the same amount with the same idempotency key replays instead; 422 invalid amount (scale 2, positive).
- Docs, Scalar and docs tests updated; HANDOFF updated.

## Tasks
- [ ] T33 Refunds/reversals: migration, refund entity and events, per-transaction locking, `REFUND` job, port method + Payphone adapter via a fake server, capability guard use, API (merchant and admin), webhooks, limits integration, docs, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files; DO NOT START until the preconditions are met)

## Acceptance
- Default suite and postgres group green; no real Payphone call anywhere; no secrets in logs/events/payloads/responses.
- Tests prove: only APPROVED transactions; amounts never exceed refundable even under many concurrent requests (H2 and PostgreSQL); window cutoff computed in `America/Guayaquil` with a controllable Clock (19:59:59 allowed, 20:00:00 refused, next day refused); partial refused when not declared; capability missing/disabled by the tenant refuses; exact provider request (path, token, body) against the fake server; transient failures retried, permanent ones final; events, webhooks (once), idempotent replay per API key; transaction status unchanged; reports/limits math for refunded amounts; tenant isolation; scopes; docs.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/apikeys/** (new scopes only)
- src/main/java/com/kodicia/billing/reports/**
- src/main/java/com/kodicia/billing/outbox/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- the next free migration under src/main/resources/db/migration/
- src/test/java/com/kodicia/billing/**
- odd/HANDOFF.md
- odd/tasks/refunds.md

## Progress / evidence
(pending)

## Next step
Widget, dashboard front.

## Execution split (decided 2026-10-08, two writers in parallel)
- T35a (worktree session dev-k2, branch `feat/observability`, based on main + T38): everything that does NOT need the roles module: migrations (use V28 and V29 only; V26 and V27 belong to T40, V24 and V25 are T38), refund entity and events, `transactions.refunded_amount`, the per-transaction lock, the generic `reverse(...)` port method and registry use guarded by the T32 `REVERSAL` capability, the fake provider adapters (Payphone same-day-until-20:00 reversal against the fake server, plus a second fake provider allowing partial refunds with no same-day limit), the `REFUND` outbox job, webhooks `refund.completed` and `refund.failed`, metrics, the merchant API under API key scopes `refunds:write` and `refunds:read` (new, absent from existing keys), limits integration, reports additive fields, docs, tests, e2e scenario 11. Staff and tenant-portal endpoints are NOT part of T35a.
- T35b (after T40 lands in main): staff endpoints (`POST /api/v1/admin/transactions/{publicId}/refunds`, `GET /api/v1/admin/refunds`, `GET /api/v1/admin/refunds/{publicId}`) with `@RequiresPermission("refunds:write"|"refunds:read")`, the tenant portal refund endpoints under `/api/v1/tenant/**`, the PLATFORM and TENANT permissions `refunds:read|write` added to the catalog (the catalog already lists the TENANT ones), audit rows (`REFUND_REQUEST`, `REFUND_CANCEL` if any) through `AdminAuditService`, and the e2e additions.
