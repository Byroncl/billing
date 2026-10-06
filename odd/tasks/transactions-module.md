# Feature: transactions-module

Locator: `odd/tasks/transactions-module.md` · Engram topic: `odd/transactions-module/tasks` (mirror pending: Engram session registration fails)

## Objective
Sixth module of kodicia-billing: how a tenant charges its end customers. Agreed flow (Stripe-style checkout sessions, chosen by the user because a secret API key must never reach a browser):
1. The tenant's BACKEND calls the merchant API with its secret API key (`X-API-Key`) to create a checkout session. The tenant sends `externalId` (the tenant's own id for the user/order), `amount`, `description`, `gatewayCode` and a free `metadata` JSON object. The tenant is derived from the API key, never from the body.
2. The response carries a one-time `token` (shown once, stored only as SHA-256 hash) with a short expiry. The tenant passes this token to the embeddable widget (separate project, later).
3. The WIDGET (browser) uses only the session token (`X-Checkout-Token`) to read the session and to pay it. Paying creates a transaction.
Currency is always USD and the platform is Ecuador-only (`BillingConstants` in `configurations.domain`: no currency column).

## Roadmap order
tenants, users, apikeys, gateways, configurations (all done) -> transactions (this)

## Constraints
- Same stack and layering as the other modules: controller, usecase, service, domain, repository, dto. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Baseline: 258 tests green.
- Artifacts in English. No commits (not a git repo). No deletion endpoints.
- Schema owned by Flyway: `V6__create_checkout_and_transactions.sql` (V1..V5 exist, never edit them).
- Real calls to external gateways are out of scope (the user integrates gateways himself, later). The module defines a hexagonal port `transactions/adapter/PaymentGatewayAdapter` (`String code()`, `ChargeResult charge(ChargeRequest)`) plus a registry that resolves by gateway code; with no adapter registered for the code, the transaction simply stays PENDING. Tests use a fake adapter. Do NOT add any real gateway implementation.
- Secrets (session token, API key) never logged, never in toString, never returned after creation.
- Existing admin endpoints (tenants, users, api-keys, gateways, settings, limits) stay unauthenticated for now; the dashboard login is a separate future module. Only the two new surfaces below are authenticated.

## T8 Authentication of merchant and checkout surfaces
Package `com.kodicia.billing.auth`.
- `ApiKeyAuthenticationFilter` (OncePerRequestFilter, no Spring Security dependency) applies ONLY to `/api/v1/merchant/**`. Reads `X-API-Key`, hashes it with SHA-256 (reuse `apikeys.service.ApiKeySecrets`), looks up by hash (add `findByKeyHash` to ApiKeyRepository). Rejects with 401 ProblemDetail when missing/unknown/inactive/expired, or when the tenant is inactive or blocked. Exposes an authenticated principal (tenant internal id + public id, api key id, scopes) through a request-scoped holder / request attribute. Per-endpoint scope check: missing scope -> 403 ProblemDetail. Updates `last_used_at` on success (add the setter/`markUsed(Instant)` to ApiKey; do not bump `version` noisily if avoidable, but correctness first).
- `CheckoutTokenFilter` applies ONLY to `/api/v1/checkout/**`. Reads `X-Checkout-Token`, hashes, looks up the session by token_hash; 401 when missing/unknown, 410 Gone ProblemDetail when the session is expired or already completed/cancelled (for the read endpoint expired/completed sessions still answer 410 too).
- Error bodies are RFC 7807 ProblemDetail JSON written by the filters themselves (same shape as GlobalExceptionHandler).
- T8 tests (filters over a tiny test controller or MockMvc against the real endpoints): missing/invalid/inactive/expired key, blocked tenant, missing scope 403, valid key passes, last_used_at updated, checkout token cases.
Order of work: T8 first, then T9 (T9 endpoints need the filters).

## T9 Transactions module
Package `com.kodicia.billing.transactions`.
Tables:
- `checkout_sessions`: id BIGINT identity PK · public_id UUID unique · tenant_id FK -> tenants(id) · tenant_gateway_id FK -> tenant_gateways(id) · external_id VARCHAR(100) NOT NULL · amount NUMERIC(12,2) NOT NULL (> 0) · description VARCHAR(255) NULL · metadata JSON NULL · token_hash VARCHAR(64) NOT NULL UNIQUE · status VARCHAR(20) (OPEN, COMPLETED, CANCELLED; expiry is derived from expires_at, not stored) · expires_at TIMESTAMPTZ NOT NULL · created_at, updated_at · version.
- `transactions`: id BIGINT identity PK · public_id UUID unique · tenant_id FK · tenant_gateway_id FK · checkout_session_id FK UNIQUE (one transaction per session) · external_id VARCHAR(100) NOT NULL (copied from the session) · amount NUMERIC(12,2) NOT NULL · description VARCHAR(255) NULL · metadata JSON NULL · status VARCHAR(20) (PENDING, APPROVED, DECLINED, FAILED) · gateway_reference VARCHAR(100) NULL · created_at, updated_at · version. Indexes on (tenant_id, created_at), (tenant_id, external_id).
- `metadata`: free JSON object from the tenant, mapped with `@JdbcTypeCode(SqlTypes.JSON)` (must work on H2 for tests and PostgreSQL in prod; if H2 forces a different mapping, document the deviation). Max 4 KB serialized, must be a JSON object (400 otherwise). Never interpreted by the platform.
- `externalId` is NOT unique (retries after a failed payment create a new session with the same externalId); the list endpoint filters by it. Document this and that there is no idempotency key yet.

Merchant API (header `X-API-Key`; tenant derived from the key):
- POST `/api/v1/merchant/checkout-sessions` (scope `transactions:create`): body externalId (required, <=100), amount (required, USD, >0, max 2 decimals), description?, gatewayCode (required), metadata? (JSON object), expiresInSeconds? (default 900, min 60, max 3600). Rules: the gateway must exist, be active in the catalog and be ENABLED for this tenant (else 409 ProblemDetail). Tenant limits from `configurations` are enforced here: amount <= maxTransactionAmount; monthly count and monthly amount computed over this tenant's transactions with status in (PENDING, APPROVED) created in the current calendar month in `America/Guayaquil` (use `BillingConstants`), counting this new amount; violation -> 422 ProblemDetail naming the limit. 201 + Location; response: publicId, externalId, amount, currency "USD", description, gatewayCode, status, expiresAt, `token` (only here), createdAt.
- GET `/api/v1/merchant/checkout-sessions/{publicId}` and GET `/api/v1/merchant/transactions/{publicId}` (scope `transactions:read`; 404 if it belongs to another tenant).
- GET `/api/v1/merchant/transactions` list (scope `transactions:read`): filters status, externalId, gatewayCode, createdFrom, createdTo (inclusive ISO-8601), page/size/sort like the other modules (sort whitelist createdAt, amount, status; default createdAt,desc), shared PageResponse.
Widget API (header `X-Checkout-Token`):
- GET `/api/v1/checkout/session`: public view only: amount, currency, description, gatewayCode and gateway name, status, expiresAt (NO tenant data, NO metadata, NO externalId).
- POST `/api/v1/checkout/session/pay`: re-checks the limits (race safety), creates the transaction PENDING, marks the session COMPLETED in the same DB transaction, then calls the gateway adapter if one is registered for the gateway code and maps its `ChargeResult` to the status/gateway_reference. Response: transactionPublicId, status. A second pay on the same session -> 410.
Response never contains numeric ids, token_hash or API key data. DELETE/PATCH not supported (405). Errors RFC 7807.

## Tasks
- [x] T8 Merchant/checkout authentication (filters, principal, last_used_at, 401/403/410 ProblemDetail, tests) (route: delegated writer session dev-k; trigger: 2+ non-trivial files)
- [ ] T9 Transactions module: V6, domain, repositories, services, use cases, controllers/DTOs, gateway adapter port + registry, limits enforcement, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green in the REAL tree (baseline 258).
- Test-first: RED observed before implementation for each task (runner `./mvnw -B test`); if RED can only be shown by temporarily moving code, say so.
- Tests prove: tenant derived from the key (body cannot override it), cross-tenant 404, scopes enforced, token and key hashes never exposed, one-time token, expiry 410, limits 422 (single max, monthly count, monthly amount, boundary values and month boundary in America/Guayaquil), gateway not enabled 409, adapter result mapped, metadata round-trip, double pay 410.

## Progress / evidence
### T8 (done)
- RED: tests written first (`auth/ApiKeyAuthenticationFilterTest`, `auth/CheckoutTokenFilterTest`, 26 tests); `./mvnw -B test` before any main code failed with COMPILATION ERROR (cannot find symbol: MerchantPrincipal, MerchantContext, CheckoutSessionLookup, CheckoutSessionAccess, CheckoutContext, ApiKeyRepository.findByKeyHash).
- GREEN: `./mvnw -B test` -> Tests run: 284, Failures: 0, Errors: 0 (258 baseline + 26 new), BUILD SUCCESS.
- Files: main `auth/{ApiKeyAuthenticationFilter,CheckoutTokenFilter,ApiKeyAuthenticator,AuthFilterConfig,MerchantPrincipal,MerchantContext,MissingScopeException,CheckoutSessionLookup,CheckoutSessionAccess,CheckoutContext,ProblemResponses,RequestPaths}`; modified `ApiKeyRepository` (findByKeyHash, touchLastUsed), `GlobalExceptionHandler` (MissingScopeException -> 403).
- API: merchant filter on `/api/v1/merchant/**`, header `X-API-Key`; 401 missing/blank/unknown/inactive/expired key or inactive/blocked tenant. Endpoints call `MerchantContext.requireScope(ApiKeyScope.X)` (403 if missing) or `MerchantContext.require()`. Checkout filter on `/api/v1/checkout/**`, header `X-Checkout-Token`; 401 missing/unknown, 410 expired/COMPLETED/CANCELLED; endpoints use `CheckoutContext.require()`. Bodies are application/problem+json (type, title, status, detail, instance), fixed messages, no secrets.
- Notes/deviations: (1) checkout_sessions belongs to T9, so the filter depends on port `auth.CheckoutSessionLookup.findByTokenHash(hash)` returning `CheckoutSessionAccess(id, publicId, tenantId, state OPEN|COMPLETED|CANCELLED, expiresAt)`; T9 MUST provide a bean implementing it; with no bean every checkout request is 401 (fail closed). Tests use a fake. (2) No `ApiKey.markUsed`: last_used_at is set by bulk JPQL `touchLastUsed` so `version`/`updated_at` are not bumped (bulk update clears the persistence context). (3) Filters registered via FilterRegistrationBean in a @Configuration (not @Component) so existing @WebMvcTest slices are unaffected. (4) Path matching is normalized fail-closed (decode, strip `;params`, collapse `//`, resolve `..`, case-insensitive) so URL variants cannot bypass. (5) Key header max 256 chars; authentication does hash-based lookup only (SHA-256 of the key), never compares raw secrets. (6) Authenticated last_used_at write happens on every success (no throttling).

## Next step
Embeddable widget project (outside kodicia-billing, in the parent directory), consuming the Widget API above.
