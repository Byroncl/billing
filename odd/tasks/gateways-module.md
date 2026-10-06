# Feature: gateways-module

Locator: `odd/tasks/gateways-module.md` · Engram topic: `odd/gateways-module/tasks`

## Objective
Fourth module of kodicia-billing. Kodicia integrates payment gateways itself and later enables them for its tenants. Two concepts: a platform-level catalog of gateways, and the per-tenant enablement of a gateway with that tenant's credentials/config.

## Roadmap order
tenants (done) -> users (done) -> apikeys (in progress, dev-k) -> gateways -> transactions -> configurations

## Constraints
- Same stack and layering: controller, usecase, service, domain, repository, dto. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`.
- Artifacts in English. No commits (not a git repo). No deletion endpoints: disabling is a flag.
- Schema owned by Flyway: `V4__create_gateways.sql` (V3 is reserved for apikeys, written by another session in parallel; do not touch it).
- Parallel work: another session is editing `shared/GlobalExceptionHandler.java`. Do NOT edit it. Put this module's exception mappings in its own `@RestControllerAdvice` (`gateways/controller/GatewaysExceptionHandler`) returning RFC 7807 ProblemDetail, same status conventions (404 not found, 409 conflict, 400 validation).
- Actual calls to external gateways are out of scope (that belongs to transactions); this module only manages catalog and enablement.

## Decisions taken by default (user not asked; revisit if wrong)
- Catalog entry is platform-wide, managed by Kodicia (no tenant ownership). `code` is a stable unique identifier (e.g. `STRIPE`), `name`, `description`, `is_active`.
- A tenant gateway is unique per (tenant, gateway). Credentials/config are a JSON string encrypted at rest with AES-256-GCM (random 12-byte IV prepended), key from env `GATEWAY_CREDENTIALS_KEY` (base64, 32 bytes); tests use a fixed test key in src/test/resources/application.properties. Credentials are write-only: never returned by the API, never logged, never in toString.

## Model
Table `gateways`: id BIGINT identity PK · public_id UUID unique · code VARCHAR(50) unique NOT NULL · name VARCHAR(100) NOT NULL · description VARCHAR(500) NULL · is_active BOOLEAN default true · created_at, updated_at TIMESTAMPTZ NOT NULL · version BIGINT.
Table `tenant_gateways`: id BIGINT identity PK · public_id UUID unique · tenant_id BIGINT FK -> tenants(id) · gateway_id BIGINT FK -> gateways(id) · credentials_encrypted TEXT NOT NULL · is_enabled BOOLEAN default true · created_at, updated_at TIMESTAMPTZ NOT NULL · version BIGINT · UNIQUE (tenant_id, gateway_id).

## API
- Catalog `/api/v1/gateways`: POST (create), GET /{publicId}, GET list (filters active, code, name; page/size/sort like users), PATCH /{publicId} (name, description; code immutable), POST /{publicId}/activate, /deactivate.
- Enablement `/api/v1/tenants/{tenantPublicId}/gateways`: POST (body gatewayPublicId, credentials JSON object; 409 if already enabled for tenant; 409/400 if catalog gateway inactive), GET /{publicId}, GET list (filters enabled, gatewayCode), PATCH /{publicId} (replace credentials), POST /{publicId}/enable, /disable. Response: publicId, tenantPublicId, gateway {publicId, code, name}, enabled, createdAt, updatedAt, version (never credentials, never numeric id).
- DELETE -> 405 everywhere. No-op state calls do not change updatedAt/version.

## Tasks
- [x] T6 Gateways module: migration V4, crypto component, domain, repositories, services, use cases, controllers/DTOs, own exception advice, tests (route: delegated writer session; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green (baseline 114 tests at start; apikeys tests from the other session may appear meanwhile).
- Test-first: RED observed before implementation.
- Tests prove: credentials are stored encrypted (not plaintext in DB), never appear in responses, decrypt round-trip works, tenant+gateway uniqueness.

## Progress / evidence
- T6 RED (dev2): COMPILATION ERROR, 100 errors (javac cap), gateways tests referenced types that did not exist yet.
- T6 GREEN: `./mvnw -B test` -> Tests run: 211, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (156 previous incl. apikeys + 54 gateways + 1 context). Run by dev2 and re-run by the orchestrator in a scratchpad copy excluding configurations/V5 (in-progress work of another session).
- Files: V4__create_gateways.sql (gateways, tenant_gateways, UNIQUE(tenant_id, gateway_id)); gateways/{domain,dto,repository,service,usecase,controller}, including service/CredentialsCipher (AES-256-GCM, 12-byte IV prefix) and controller/GatewaysExceptionHandler (own @RestControllerAdvice); tests under src/test/java/.../gateways/** (8 classes); application.properties (+gateway.credentials.key=${GATEWAY_CREDENTIALS_KEY:}) and test application.properties (fixed test key). GlobalExceptionHandler, V3 and apikeys untouched.
- Proven by tests: credentials stored encrypted (raw column has no secret text), decrypt round-trip, credentials and numeric id never in responses, (tenant, gateway) and code uniqueness at DB level, duplicate enable -> 409, inactive catalog gateway -> 409, DELETE -> 405, no-op state calls keep updatedAt/version.
- Notes: PATCH with credentials always bumps updatedAt/version (ciphertext differs per call). A race on a unique constraint surfaces as unmapped DataIntegrityViolationException (500); normal duplicate paths return 409 via pre-check. The app fails at startup if GATEWAY_CREDENTIALS_KEY is missing, not base64 or not 32 bytes: production needs that env var. TenantGatewayService.decryptCredentials exists for the transactions module and is not exposed by the API. Risk tier: high (credentials).

## Next step
Module `transactions`.
