# Feature: public-keys

Locator: `odd/tasks/public-keys.md` · Engram topic: `odd/public-keys/tasks` (mirror pending: Engram saves fail from the writer sessions)

## Objective
Give every API key a paired PUBLIC key (Stripe-style pair: secret key for the tenant's server, publishable key for the browser widget). Decided with the user: tenants create the key pair, their backend uses the secret key to create checkout sessions, and the widget sends the public key together with the one-time session token; the backend validates BOTH and checks that they belong together.
Honest security note (put it in the evidence and the docs): a public key is NOT a secret. The real protection of the widget stays the one-time session token, the per-tenant `allowedOrigins` and the secret-key requirement to create sessions. What the pair adds is: the widget identifies itself, a token cannot be used with another key's public key, deactivating or expiring a key kills its in-flight sessions, and a public key can be rotated without touching the secret.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test` (baseline: the suite after T22/T23, dev-k reports it) and the postgres group. Real RED first. Artifacts in English. Do not commit.
- Schema: next free migration version. Nothing is deployed yet, so the widget API contract may change, but existing `apikeys`/`transactions` behavior and tests must keep passing (adapt tests mechanically where the widget headers change).
- Never read or print the user's real `.env`. Do not touch containers.

## Design
- Public key format: `kod_pk_` + 24 random base64url characters (144 bits, SecureRandom). Stored in clear in `api_keys.public_key VARCHAR(64) UNIQUE` (nullable for pre-existing rows; every newly created key always gets one). Returned in EVERY `ApiKeyResponse` (it is not secret) and in the creation response next to the one-time secret.
- Rotation: `POST /api/v1/tenants/{tenantPublicId}/api-keys/{publicId}/public-key` generates (or regenerates for old keys) a new public key and returns it; the secret and the key's other settings do not change; the old public key stops working immediately. Admin endpoint, protected like the rest of the admin API (platform token).
- Sessions remember their creator: new column `checkout_sessions.api_key_id` (FK to api_keys, nullable for old rows, set at creation from the authenticated merchant principal). Since T26 an idempotent replay only ever matches the SAME API key (the `Idempotency-Key` scope is per API key), so a replay returns the original session of that key; another key of the tenant using the same string gets its own session.
- Widget API (`/api/v1/checkout/**`): requests must carry BOTH headers `X-Checkout-Token` and `X-Public-Key`. The filter resolves the token to its session (existing behavior) and the public key to an API key, and requires: the key exists, is active and not expired, belongs to the session's tenant, the session's `api_key_id` equals that key's id, and the tenant is active and not blocked. ANY failure (missing header, unknown or mismatched key, deactivated key) answers the same generic 401 as a bad token (do not reveal which part failed). Sessions with a NULL `api_key_id` (old rows) are rejected. The existing exact-path rules for the `/session/result` exception, Origin check and CORS stay; the CORS preflight must also allow the `X-Public-Key` request header.
- DB connection failures in this new lookup fail closed with 503 like the other filter lookups (T23).
- `allowedIps` of the API key do NOT apply to widget calls (they come from browsers); only to the merchant API, as today.
- Docs: add a `PublicKey` apiKey security scheme (header `X-Public-Key`) next to `CheckoutToken` on the widget group; document the pair semantics and the caveat above in the merchant group description; update docs tests.
- Logging: public keys may appear in logs but secrets and tokens never.

## Tasks
- [x] T24 Public key pair: migration, key generation/rotation, session-to-key binding, widget filter validation of both keys, docs, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- Default suite and postgres group green in the REAL tree.
- Tests prove: new keys carry a well-formed unique public key shown in create and read responses; the secret is still shown only once; rotation changes only the public key and kills the old one; widget calls need both headers; wrong public key, another tenant's public key, a deactivated or expired key, a key that did not create the session, a blocked tenant, missing public header: all give the same 401 body; the happy path works for GET session, POST pay and GET result; old-session (NULL api_key_id) rejection; preflight allows `X-Public-Key`; docs list the new scheme only on the widget group; no secret or token in logs.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/apikeys/**
- src/main/java/com/kodicia/billing/auth/**
- src/main/java/com/kodicia/billing/transactions/**
- src/main/java/com/kodicia/billing/docs/**
- src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java
- the next free migration under src/main/resources/db/migration/
- src/test/java/com/kodicia/billing/**
- odd/tasks/public-keys.md

## Progress / evidence
T24 done (writer session dev-k, route delegated; not committed).

**RED (observed before implementing):** skeleton only (migration V15, entity fields, port types, filter constructor, stub generator/rotation). `./mvnw -B test`: 1255 run, 44 failures + 81 errors (the errors were NPEs of fixtures because the stub generator returned null). With the stub generator made non-null, the behavioural RED on the widget was: `PublicKeyWidgetApiTest` 11 of 14 failed (token only, public key only, wrong/other-tenant/other-key/deactivated/expired/blocked/NULL api_key_id all answered 200 instead of the generic 401; the merchant API did not store `api_key_id`; the preflight did not allow `X-Public-Key`), while the existing widget tests (which already send both headers) still passed because the filter ignored the new header.

**GREEN:** default suite `./mvnw -B test`: 1255 tests, 0 failures (baseline 1191 + 64). Postgres group `./mvnw -B test -Dgroups=postgres -DexcludedGroups=`: 386 tests, 0 failures (baseline 359 + 27). Testcontainers hygiene: container names before/after identical (10 names, no leftover `org.testcontainers=true` container).

**Design as built**
- Public key: `kod_pk_` + 24 base64url characters (18 bytes from `SecureRandom`), `api_keys.public_key VARCHAR(64) NULL UNIQUE`. Returned in EVERY `ApiKeyResponse` (`publicKey`) and in the create response next to the one-time secret (the secret is still returned only by create). Exact-match lookup (`ApiKeyRepository.findByPublicKey`, re-checked with `equals` in `PublicKeyLookupAdapter`).
- Rotation: `POST /api/v1/tenants/{tenantPublicId}/api-keys/{publicId}/public-key` -> 200 `ApiKeyResponse` with the new key; unknown tenant, unknown key or a key of another tenant -> 404; missing token 401, tenant token 403 (existing `/api/v1/tenants` protection, proven by tests). Secret hash/prefix/scopes/IPs/expiry/active unchanged; the old public key stops resolving in the same transaction. Choice: `updatedAt` is touched and the JPA `@Version` bumps like for any entity change (no special bypass).
- Widget (`/api/v1/checkout/**`): `X-Checkout-Token` AND `X-Public-Key` required (each header capped at 256 chars, the public key must be exactly one header value). Order: header sanity (no DB) -> token lookup -> public key checks -> origin -> state. The key must exist, be active and unexpired (expiry instant exclusive), its tenant active and not blocked, belong to the session's tenant, and equal the session's `api_key_id` (NULL = old session = rejected). Every failure is `ProblemResponses.write(401, "Missing or invalid checkout token or public key.")`: one code path, same status/headers/body as a bad token (proven in `CheckoutPublicKeyFilterTest` at filter level and `PublicKeyWidgetApiTest` on all three endpoints, 16 scenarios, comparing status + all headers + body with a bad-token reference). A connection failure in the new lookup goes through `DatabaseFailures.failClosed` (503 + Retry-After, no CORS headers, origin policy never consulted). Absent `PublicKeyLookup` bean = 401 (fail closed). Exact-path rule for `GET /session/result`, Origin check and CORS semantics unchanged; preflight allows `X-Checkout-Token, X-Public-Key, Content-Type` and still needs no token/tenant.
- Sessions: `checkout_sessions.api_key_id` set from the authenticated `MerchantPrincipal.apiKeyId()` (plain and idempotent paths); an idempotent replay returns the stored session, so it keeps the ORIGINAL key even when another key of the tenant replays (that other key's public key then does not open the replayed token). `allowedIps` still only apply to the merchant API.
- Docs: `PublicKey` apiKey scheme next to `CheckoutToken` on the widget group only, as ONE security requirement per operation (both needed); merchant description explains the pair and the honest caveat; admin docs list the rotation operation and `publicKey` fields; widget 401 text updated.
- Logging: nothing new logs a token or secret; test `noSecretOrTokenEverReachesTheLogsAndTheSecretIsNeverEchoed` scans every log line of success, failure and create flows.

**Honest security note (kept in the docs):** a public key is NOT a secret and anyone who can read the page can read it. The real protection of the widget stays the one-time session token, the tenant's `allowedOrigins` and the secret key needed to create sessions. The pair adds identification, a token that cannot be used with another key's public key, kill-switch semantics (deactivating or expiring a key, or blocking the tenant, kills in-flight sessions) and rotation without touching the secret. Residual weakness: someone holding a stolen token AND the (public) key of its creator passes this check; origin and token expiry are what stop that.

**Migration V15** (`V15__api_key_public_key.sql`):
```sql
ALTER TABLE api_keys ADD COLUMN public_key VARCHAR(64);
ALTER TABLE api_keys ADD CONSTRAINT uq_api_keys_public_key UNIQUE (public_key);
ALTER TABLE checkout_sessions ADD COLUMN api_key_id BIGINT;
ALTER TABLE checkout_sessions ADD CONSTRAINT fk_checkout_sessions_api_key FOREIGN KEY (api_key_id) REFERENCES api_keys (id);
CREATE INDEX idx_checkout_sessions_api_key_id ON checkout_sessions (api_key_id);
```

**Files (main):** `apikeys/domain/ApiKey`, `apikeys/dto/ApiKeyResponse`, `apikeys/dto/CreatedApiKeyResponse`, `apikeys/repository/ApiKeyRepository`, `apikeys/service/ApiKeySecrets`, new `apikeys/service/PublicKeyLookupAdapter`, `apikeys/usecase/CreateApiKey`, new `apikeys/usecase/RotateApiKeyPublicKey`, `apikeys/controller/ApiKeyController`; `auth/CheckoutTokenFilter`, `auth/CheckoutCorsPreflightFilter`, `auth/AuthFilterConfig`, `auth/CheckoutSessionAccess`, new `auth/PublicKeyAccess`, new `auth/PublicKeyLookup`; `transactions/domain/CheckoutSession`, `transactions/service/{CheckoutSessionService,IdempotentCheckoutSessions,CheckoutSessionLookupAdapter}`, `transactions/usecase/CreateCheckoutSession`, `transactions/controller/MerchantCheckoutSessionController`; `docs/OpenApiConfig`, `docs/ProblemResponsesCustomizer`; migration V15.

**Tests:** new `CheckoutPublicKeyFilterTest`, `FakePublicKeys`, `PublicKeyWidgetApiTest` (+ `PgPublicKeyWidgetApiTest`), `ApiKeyPublicKeyApiTest` (+ `PgApiKeyPublicKeyApiTest`), new cases in `ApiKeySecretsTest`, `ApiKeyUseCasesTest`, `ApiKeyRepositoryTest`, `ApiKeyControllerTest`, `ApiDocsTest`, `PgSchemaTest` (V15 DDL, migration count 15). Existing tests adapted mechanically (no assertion weakened): `TransactionsTestSupport` (Merchant gets `ApiKey key`, keys get a public key, seeded sessions bind to the key, `widgetHeaders(token)` helper), `AdminReportsTestSupport` and `PgIntegrationTest` (Merchant constructor), `CheckoutWidgetApiTest`, `CheckoutResultApiTest`, `WebhookCommittedFlowTest`, `ChargeCommittedFlowTest`, `MonthlyLimitConcurrencyTest` (send both headers via the helper), `PgDatabaseOutageTest` (extra header), `CheckoutTokenFilterTest`, `CheckoutOriginFlowTest` (preflight allow-headers now includes `X-Public-Key`), `CheckoutResultAccessTest`, `DatabaseOutageFiltersTest` (new lookup bean/header). Cleanup order of the committed tests needed no change (they already delete `checkout_sessions` before `api_keys`).

**Deviations / notes:** the old `ApiKey.create` and `CheckoutSession.create` overloads without the key were kept only for fixtures at T24 and REMOVED in T27 (see the T27 note below); no retry on a public key collision (2^-144, UNIQUE would surface as a 500); failure body text is now "Missing or invalid checkout token or public key.".

### T27 note (factories)
`ApiKey.create` now has a single factory that requires a public key (null or blank throws `IllegalArgumentException`), and `CheckoutSession.create` a single factory that requires `apiKeyId` (null throws `IllegalArgumentException`); the T24 overloads kept for fixtures are removed, so no production path can create a key or session that can never pass the widget. Pre-V15 rows keep their NULL columns (migrations frozen); tests simulate them by nulling the field after construction. Details: `odd/tasks/hardening.md` (T27).

## Next step
T25 Payphone link integration (the widget will send both headers).
