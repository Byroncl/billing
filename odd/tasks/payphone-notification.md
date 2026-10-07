# Feature: payphone-notification

Locator: `odd/tasks/payphone-notification.md` · Engram topic: `odd/payphone-notification/tasks` (mirror pending: Engram saves fail from the writer sessions)

## Objective
Receive Payphone's "notificacion externa" so approved payments are noticed within seconds without polling, which also protects the 30 GET/min status budget. The notification is UNAUTHENTICATED by Payphone's own design, so it is treated purely as a HINT: we never apply its content, we only use it to check the transaction right now with a server-to-server query using the tenant's own token.

## Verified facts (https://docs.payphone.app/notificacion-externa, read 2026-10-07; re-verify before relying)
- Payphone POSTs JSON to a webhook URL configured by the merchant, only for APPROVED transactions ("Solo se notifican transacciones aprobadas"), for any Payphone integration (link, box, button, API Sale). HTTPS with a valid SSL certificate is required.
- "El metodo debe llamarse: NotificacionPago": the doc does not say whether that is a path segment; the safe reading is that the URL path must end in `NotificacionPago`.
- Payload fields are PascalCase: `Amount` (int), `AuthorizationCode`, `ClientTransactionId`, `StatusCode` (2 canceled, 3 approved), `TransactionStatus`, `StoreId`, `TransactionId` (Payphone's id, int) and optional `PhoneNumber`, `Email`, `CardType`, `Bin`, `CardBrand`, `CardBrandCode`, `Document`, `Currency`, `Reference`, `AdditionalData`, `DeferredCode/Message/Deferred`, `Taxes`, `Products`. Several are PERSONAL DATA (email, phone, document, bin).
- The merchant must answer JSON `{"Response": true|false, "ErrorCode": "<code>"}` with codes 000 ok, 111 deserialization failed, 222 generic error, 333 TransactionId duplicate, 444 required fields null/empty, 666 StoreId does not exist, 777 StoreId inactive.
- NOT documented: where/how the URL is registered in Payphone (per store or per account), retry policy, timeouts, ordering, any signature, secret, header or IP list. Therefore: no authenticity can be assumed.
- UNVERIFIED until the user registers a real URL: exact path expectations, whether tests/sandbox send notifications, retries.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` and the postgres group. Real RED first. Artifacts in English. Do not stage or commit.
- Depends on T30 (events, statuses), T32 (capabilities: this is the `EXTERNAL_NOTIFICATION` capability) and T28 (status budget) being finished and committed.
- PERSONAL DATA RULE: the payload (email, phone, document, bin, card data, authorization code) is NEVER stored, logged, put in job payloads, events, responses or error messages. Read only `ClientTransactionId` (and `StoreId`/`TransactionId` for matching) and discard the rest immediately; tests scan logs and tables.
- Never open or print the user's real `.env`, never call the real Payphone (fake loopback server only), do not touch containers.
- Next free migration version.

## Design
- Public endpoint (no token, outside every protected prefix and outside the merchant/checkout/admin prefixes): `POST /api/v1/webhooks/payphone/{endpointKey}/NotificacionPago`. `{endpointKey}` is a random unguessable value (at least 128 bits, URL-safe) generated per tenant gateway and stored in `tenant_gateways.notification_key` (unique, nullable; created lazily when first requested). It identifies the tenant gateway so we use the RIGHT token for the confirming query; it is an identifier, not proof of authenticity.
- Handler logic, all fast (target well under 1 s; no Payphone call inside the request): parse with a tolerant JSON reader (case-insensitive keys, size cap 16 KB, ignore unknown fields); require `ClientTransactionId` (blank -> 444); resolve the tenant gateway by key (unknown -> 666, gateway disabled/inactive -> 777, malformed JSON -> 111, anything unexpected -> 222 without detail); find the transaction by (tenant gateway, `gateway_client_ref` = `ClientTransactionId`); if unknown, still answer success `{"Response": true, "ErrorCode":"000"}` (do not reveal existence). If the transaction is in-flight, make its `VERIFY` job due immediately (move `next_attempt_at` to now; if no job exists create one; at most one job per transaction as today) and record an event `PROVIDER_NOTIFIED` with source `NOTIFICATION` and the provider code from `StatusCode` (fixed 2/3 only). If it is already final, answer success and do nothing (replays and duplicates are idempotent; do not use 333). The VERIFY job then confirms with `Sale/client` using the tenant's token and applies the result through the guarded path with source `NOTIFICATION`. A forged or wrong notification can therefore at worst trigger one extra status query, bounded by the existing `last_checked_at` throttle and the T28 status budget; add a test that 1000 spoofed notifications for one transaction cause at most one query per throttle window.
- Admin view: tenant gateway responses (platform token) gain `notificationUrl` for gateways whose adapter declares `EXTERNAL_NOTIFICATION`, built from a new property `kodicia.public-base-url` (must be `https`, no default: when unset the field is omitted and the response carries a hint that it must be configured), plus `POST /api/v1/tenants/{tenantPublicId}/gateways/{publicId}/notification-key` to generate or ROTATE the key (the old one stops working immediately). The user pastes the URL into Payphone's portal himself. Merchant API never exposes it.
- Payphone adapter: declares `EXTERNAL_NOTIFICATION` with `{approvalsOnly: true, pathSuffix: "NotificacionPago"}`; the endpoint class lives in the payphone package and is the only place that knows the payload shape; nothing Payphone-specific enters shared code (the T31 architecture guard must stay green).
- Polling stays as the fallback (customers may close the browser, notifications are only for approvals, delivery is not guaranteed); do NOT slow the VERIFY schedule automatically in this task.
- Failure behavior: a database outage answers the standard 503 (Payphone will retry according to its own policy, unknown); the endpoint never answers 5xx for malformed input.
- Docs: new endpoint documented in a small public `webhooks` Scalar group (no security scheme, explains it is called by Payphone and treated as a hint); admin fields and the rotation endpoint documented; docs tests updated. HANDOFF: how to configure the public URL and register the notification URL in Payphone.

## Tasks
- [ ] T29 Payphone external notification endpoint: migration, key generation/rotation, endpoint + parser, hint-only verification trigger, event, admin URL field, docs, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- Default suite and postgres group green in the REAL tree; no real Payphone call; no secret or personal data anywhere.
- Tests prove: every response code path and the exact JSON shape and casing of the answers; unknown key, disabled gateway, malformed JSON, oversized body, missing id, unknown transaction (success, no leak); an approved notification for a link transaction makes it APPROVED only after the fake Payphone confirms (fake says pending -> stays AWAITING_PAYMENT, so a forged notification cannot approve anything); duplicates and replays idempotent; at most one confirming query per throttle window under a spoof flood; event `PROVIDER_NOTIFIED` with source `NOTIFICATION`; tenant isolation (a key of tenant A never touches tenant B's transaction even with a matching client ref); key rotation kills the old key; no personal data in logs, events, job payloads or any table (scan with realistic PascalCase payload containing email/phone/document/bin); the path is not under any auth filter and no auth header is required; admin `notificationUrl` only when `kodicia.public-base-url` is configured and https; docs and architecture guard.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/gateways/**
- src/main/java/com/kodicia/billing/auth/** (only if a path matcher needs the new public prefix documented; the endpoint must stay unauthenticated)
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/outbox/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- src/main/resources/application.properties (the new property only)
- the next free migration under src/main/resources/db/migration/
- src/test/java/com/kodicia/billing/**
- odd/HANDOFF.md
- odd/tasks/payphone-notification.md

## Progress / evidence
(pending)

## Next step
Widget; T33 refunds after the user's live test.
