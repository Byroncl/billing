# Feature: gateway-capabilities

Locator: `odd/tasks/gateway-capabilities.md` · Engram topic: `odd/gateway-capabilities/tasks` (mirror pending: Engram saves fail from the writer sessions)

## Objective
Different providers offer different things: Payphone gives no access to a bank catalog, another provider (the user mentions SafetyPay; NOT verified by us) does; refunds, rate limits, currencies and amount ranges also differ. Requested by the user: each provider declares what it can do, the system stores that as a JSON document ("columna de objetos") so the API, the dashboard and the widget can adapt, and shared code checks a capability before using it.

## Design decisions (agreed direction, 2026-10-07)
- SOURCE OF TRUTH is the adapter (code): `PaymentGatewayAdapter.capabilities()`. The `gateways.capabilities` JSON column is a mirror synchronized at startup so the API/dashboard can read it without loading adapter code, and it can never claim something the code cannot do. A tenant can only RESTRICT capabilities (disable some), never add.
- Closed vocabulary with optional typed parameters, versioned. Not free-form.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` and the postgres group. Real RED first. Artifacts in English. Do not stage or commit.
- Next free migration version. JSON mapping must work on H2 and PostgreSQL (reuse the `@JdbcTypeCode(SqlTypes.JSON)` approach already used for `metadata`).
- Depends on T31 (`odd/tasks/gateway-decoupling.md`) and T30 (`odd/tasks/transaction-history.md`) being finished and committed. `GatewayRateLimits`/`rateLimits()` from T31 becomes PART of the capability document; keep `rateLimits()` as a compatibility method derived from it.
- Never open or print the user's real `.env`, never call the real Payphone, do not touch containers.

## Capability model
- `Capability` enum (closed): `LINK_PAYMENT`, `DIRECT_CHARGE`, `STATUS_QUERY`, `EXTERNAL_NOTIFICATION`, `BANK_CATALOG`, `REVERSAL`, `PARTIAL_REFUND`, `TOKENIZATION`, `INSTALLMENTS`. Adding a value is a code change reviewed with its adapter.
- `GatewayCapabilities` record: `int version` (document schema version, starts at 1), `Map<Capability, Map<String,Object>> supported` (each entry may carry typed parameters), `Set<String> currencies`, `BigDecimal minAmount`, `BigDecimal maxAmount`. Parameter conventions: `STATUS_QUERY` -> `{maxPerMinute}`; `LINK_PAYMENT` -> `{linksPerMinute, ttlHoursMin, ttlHoursMax}`; `REVERSAL` -> `{partial: boolean, cutoffLocalTime, zone, sameDayOnly}`; `BANK_CATALOG` -> `{}` (the adapter would expose the catalog through its own port method in a later task).
- Defaults when an adapter does not override: derived from `flow()` (`SERVER_CHARGE` -> `DIRECT_CHARGE`, `LINK` -> `LINK_PAYMENT`) plus `STATUS_QUERY` if it implements `queryStatus`; currencies `USD`.
- Payphone declares (from its docs, verified 2026-10-07; re-check before relying): `LINK_PAYMENT` (30 POST/min, TTL 1..24 h), `STATUS_QUERY` (30 GET/min), `EXTERNAL_NOTIFICATION` (approvals only), `REVERSAL` with `{partial: false (not documented, treat as unsupported), sameDayOnly: true, cutoffLocalTime: "20:00", zone: "America/Guayaquil"}` (https://docs.payphone.app/api-reverse). It does NOT declare `BANK_CATALOG`. Declaring `REVERSAL` here is allowed only if the capability stays UNUSED until the reversal task (T33); if the writer prefers, declare it with a `status: "documented-not-implemented"` parameter or leave it out until T33. Say which in the evidence.

## Storage and sync
- Migration: `gateways.capabilities` JSON NULL, `gateways.capabilities_synced_at` TIMESTAMPTZ NULL; `tenant_gateways.disabled_capabilities` JSON NULL (an array of `Capability` names).
- `GatewayCapabilitiesSync` runs at startup (after Flyway): for each registered adapter whose `code()` matches an existing catalog gateway, write the adapter's capabilities when the stored document differs (compare semantically, not by text); one INFO line per change; NEVER create or delete catalog gateways automatically; a catalog gateway with no adapter keeps `capabilities` NULL ("unknown/unsupported"); an adapter whose code is not in the catalog is logged once at INFO. The sync is idempotent and safe with several app instances (a lost update race is harmless because both write the same value; add a test that runs it twice). It must tolerate the database being down at startup like the rest of the app (no crash loop beyond the existing startup check).
- The catalog API (`/api/v1/gateways`) returns `capabilities` read-only; any attempt to set it in create/patch bodies is rejected with 400 (documented), because the code is the source of truth.
- Tenant gateway API (existing admin endpoints): add `disabledCapabilities` (array of capability names, validated against the adapter's supported set, unknown or unsupported names -> 400) on create/patch and in responses, plus `effectiveCapabilities` computed as adapter capabilities minus disabled ones. Merchant-facing views only ever show effective capabilities.

## Using capabilities
- New merchant endpoint `GET /api/v1/merchant/gateways` (API key, scope `gateways:read`): the tenant's ENABLED gateways with `code`, `name`, `effectiveCapabilities` (and nothing about credentials). Tenant-scoped.
- Widget: `GET /api/v1/checkout/session` gains a small `features` object for the session's gateway, only safe booleans (for example `bankSelection`); no tenant data. The widget will use it later; nothing is rendered now.
- Central guard: a `CapabilityGuard` (or equivalent) used by shared code before calling an optional adapter feature, answering a clear 409/422 ProblemDetail when a tenant or provider lacks it (the first real user will be T33; add the guard and test it with a fake capability now).
- Docs: Scalar groups updated (admin catalog and tenant gateway fields, merchant endpoint, widget `features`); docs tests updated.

## Tasks
- [ ] T32 Gateway capabilities: model and adapter API, JSON mirror column with startup sync, tenant restrictions, merchant gateways endpoint, widget features, guard, docs, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- Default suite and postgres group green in the REAL tree; no real Payphone call; old tests keep their assertions.
- Tests prove: defaults derived from `flow()`; Payphone's document content; semantic comparison avoids needless writes; sync idempotent and twice-safe; no automatic catalog creation/deletion; catalog `capabilities` not writable via API; tenant restriction validation (unknown/unsupported names rejected), effective capabilities math; merchant endpoint tenant isolation, scope, no credentials; widget `features` booleans only; guard answers the documented error; a second fake provider with `BANK_CATALOG` and different limits works end to end without touching shared code; JSON round trip on H2 and PostgreSQL; docs.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/gateways/**
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- the next free migration under src/main/resources/db/migration/
- src/main/resources/application.properties (only if truly needed)
- src/test/java/com/kodicia/billing/**
- odd/HANDOFF.md
- odd/tasks/gateway-capabilities.md

## Progress / evidence
(pending)

## Next step
T28 queue (uses the declared limits), T29 notification endpoint, then T33 reversals/refunds (needs the user's live Payphone test).
