# Feature: apikeys-module

Locator: `odd/tasks/apikeys-module.md` · Engram topic: `odd/apikeys-module/tasks`

## Objective
Third module of kodicia-billing. An API key belongs to one tenant and lets that tenant's systems call the platform. Each key carries scopes (agreed with the user: scoped per group of endpoints, e.g. `transactions:create`).

## Roadmap order
tenants (done) -> users (done) -> apikeys -> gateways -> transactions -> configurations

## Constraints
- Same stack and layering as tenants/users: controller, usecase, service, domain, repository, dto. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`.
- Artifacts in English. No commits (not a git repo). No deletion endpoint: revoking = `is_active=false`.
- Schema owned by Flyway: new migration `V3__create_api_keys.sql` (V1 tenants, V2 users stay untouched).
- The secret is generated server-side (SecureRandom, >=32 bytes, URL-safe), returned ONLY in the create response, stored as SHA-256 hex hash (high-entropy secret: BCrypt not needed). Never logged, never returned again, never in toString.
- Authentication filter that consumes the keys is out of scope (later module); this module only manages keys.

## Model
Table `api_keys`: id BIGINT identity PK (internal) · public_id UUID unique (only id exposed) · tenant_id BIGINT NOT NULL FK -> tenants(id), indexed · name VARCHAR(100) NOT NULL · key_prefix VARCHAR(12) NOT NULL (non-secret, shown in responses to identify the key) · key_hash VARCHAR(64) NOT NULL UNIQUE · is_active BOOLEAN default true · expires_at TIMESTAMPTZ NULL · last_used_at TIMESTAMPTZ NULL · created_at, updated_at TIMESTAMPTZ NOT NULL · version BIGINT.
Table `api_key_scopes`: api_key_id BIGINT FK -> api_keys(id), scope VARCHAR(50) NOT NULL, PK (api_key_id, scope). Mapped with @ElementCollection of an enum `ApiKeyScope` (stored as string).
Scope catalog (enum, extendable): USERS_READ `users:read`, USERS_WRITE `users:write`, GATEWAYS_READ `gateways:read`, GATEWAYS_WRITE `gateways:write`, TRANSACTIONS_CREATE `transactions:create`, TRANSACTIONS_READ `transactions:read`, CONFIGURATIONS_READ `configurations:read`, CONFIGURATIONS_WRITE `configurations:write`. At least one scope required; unknown scope -> 400.

## API (`/api/v1/tenants/{tenantPublicId}/api-keys`)
POST (201 + Location; body: name, scopes, expiresAt? in the future; response includes `secret` once), GET /{publicId}, GET list (filters: active, name contains, scope, expired; page/size/sort like users; sort whitelist name, createdAt, expiresAt, lastUsedAt), PATCH /{publicId} (name, scopes, expiresAt), POST /{publicId}/activate, POST /{publicId}/deactivate (no-op calls do not change updatedAt/version, same as tenants). DELETE -> 405. Response fields: publicId, tenantPublicId, name, keyPrefix, scopes, active, expiresAt, lastUsedAt, createdAt, updatedAt, version (never keyHash, never numeric id; `secret` only in create response).
Errors: RFC 7807 via GlobalExceptionHandler (404 ApiKeyNotFound or tenant not found, 400 validation).

## Tasks
- [x] T5 ApiKeys module: migration V3, domain, repository, service, use cases (create, get, list, update, activate, deactivate), controller/DTOs, tests (route: delegated writer; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green (baseline 114 tests).
- Test-first: RED observed before implementation (runner: `./mvnw -B test`).
- Response never contains key hash or numeric id; secret only on create; hash verified in tests.

## Progress / evidence
- T5 RED: tests written first; `./mvnw -B test` failed at test-compile (package `com.kodicia.billing.apikeys.*` does not exist, ~200 missing-symbol errors). Test classes: ApiKeyUseCasesTest (10), ApiKeySecretsTest (4), ApiKeyRepositoryTest (11), ApiKeyControllerTest (17) = 42 new.
- T5 GREEN: all 156 tests pass (114 baseline + 42), BUILD SUCCESS on first run after implementation. Verified in a scratchpad copy without `src/*/java/.../gateways`, because a concurrent gateways writer left non-compiling tests in the shared tree (not part of this task).
- Risk tier: high (credentials). Hash verified in tests: SHA-256 known vector, secret never in toString/response (except create), tenant-isolation 404s, 405 on DELETE.
- Files: apikeys/{domain (ApiKey, ApiKeyScope, ApiKeyNotFoundException, CreatedApiKey), dto (CreateApiKeyRequest, UpdateApiKeyRequest, ApiKeyFilter, ApiKeyPageRequests, ApiKeyResponse, CreatedApiKeyResponse), repository (ApiKeyRepository, ApiKeySpecifications), service (ApiKeyService, ApiKeySecrets), usecase (Create/Get/List/Update/Activate/Deactivate ApiKey), controller/ApiKeyController}; V3__create_api_keys.sql; GlobalExceptionHandler (+ApiKeyNotFoundException 404).
- API: POST body `name`, `scopes` (e.g. `users:read`), `expiresAt`; list params `active`, `name`, `scope`, `expired`, `page`, `size`, `sort` (name, createdAt, expiresAt, lastUsedAt; default createdAt,desc). Secret format `kod_` + 43 base64url chars; `keyPrefix` = first 12 chars.
- Notes/deviations: PATCH `expiresAt` null means unchanged (expiry cannot be cleared); PATCH scopes if sent must be non-empty; scopes serialized sorted by wire value; scope filter via `isMember` (no duplicates); `expired=true` means expiresAt <= now; ON DELETE CASCADE on api_key_scopes FK; `last_used_at` has no setter yet (auth filter module later); duplicate scopes in body collapse (Set); key names not unique.

## Next step
Module `gateways`.
