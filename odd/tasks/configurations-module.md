# Feature: configurations-module

Locator: `odd/tasks/configurations-module.md` · Engram topic: `odd/configurations-module/tasks` (mirror pending: Engram session registration fails)

## Objective
Per-tenant configuration of kodicia-billing, in two parts agreed with the user: (1) settings (webhook URL, notification email) and (2) limits/rules for transactions (monthly volume, maximum value of a single transaction). The platform only operates in Ecuador and only in USD: there is NO currency column and NO timezone column; both are constants (`USD`, `America/Guayaquil`) documented in code (`shared` or `configurations/domain`), and a "month" for monthly limits means a calendar month in `America/Guayaquil`.

## Roadmap order
tenants (done) -> users (done) -> apikeys (done) -> gateways (T6, dev2) -> transactions -> configurations (this)

## Constraints
- Same stack and layering: controller, usecase, service, domain, repository, dto. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`.
- Artifacts in English. No commits (not a git repo). No deletion endpoints.
- Schema owned by Flyway: `V5__create_tenant_configurations.sql` (V3 apikeys, V4 gateways exist/are reserved: do not touch).
- Parallel work: gateways (dev2) is in progress and may leave non-compiling files under `gateways/`; do not touch them. If the shared build is broken by them, verify in a scratchpad copy that excludes `src/*/java/.../gateways` and `V4__*` and say so in the evidence.
- Enforcing limits against real transactions is out of scope (that belongs to the transactions module); this module only stores and exposes them.

## Model
Table `tenant_settings`: id BIGINT identity PK · public_id UUID unique · tenant_id BIGINT NOT NULL UNIQUE FK -> tenants(id) · webhook_url VARCHAR(500) NULL (must be https URL) · notification_email VARCHAR(255) NULL · created_at, updated_at TIMESTAMPTZ NOT NULL · version BIGINT.
Table `tenant_limits`: id BIGINT identity PK · public_id UUID unique · tenant_id BIGINT NOT NULL UNIQUE FK -> tenants(id) · max_transaction_amount NUMERIC(12,2) NULL · monthly_transaction_count_limit INTEGER NULL · monthly_transaction_amount_limit NUMERIC(14,2) NULL · created_at, updated_at TIMESTAMPTZ NOT NULL · version BIGINT.
NULL limit = no limit configured. Amounts are USD, scale 2, strictly > 0; count limit >= 1. Rule: when both `maxTransactionAmount` and `monthlyTransactionAmountLimit` are set, max single amount must be <= monthly amount limit (else 400).
One row per tenant, created lazily on first PUT.

## API
- `/api/v1/tenants/{tenantPublicId}/settings`: GET (200 with all-null defaults if no row yet; tenant not found -> 404), PUT (upsert full replacement; body webhookUrl?, notificationEmail?; null clears).
- `/api/v1/tenants/{tenantPublicId}/limits`: GET (same default behavior), PUT (upsert full replacement; body maxTransactionAmount?, monthlyTransactionCountLimit?, monthlyTransactionAmountLimit?; null clears).
- Responses: settings -> tenantPublicId, webhookUrl, notificationEmail, updatedAt, version. limits -> tenantPublicId, currency (constant "USD"), maxTransactionAmount, monthlyTransactionCountLimit, monthlyTransactionAmountLimit, updatedAt, version. Never numeric id. When no row exists `updatedAt` and `version` are null.
- DELETE/POST/PATCH not supported (405). Errors RFC 7807 via GlobalExceptionHandler (404 tenant not found, 400 validation incl. the cross-field rule, 400 for non-https URL).

## Tasks
- [x] T7 Configurations module: migration V5, domain, repositories, services, use cases (get/put settings, get/put limits), controllers/DTOs, tests (route: delegated writer session; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green (baseline: 156 tests with apikeys, excluding gateways in-progress tests).
- Test-first: RED observed before implementation (runner: `./mvnw -B test`).
- Tests prove: defaults when no row, upsert create then update (version bumps), cross-field rule, https-only URL, scale/positivity of amounts, tenant isolation (404), 405 on DELETE.

## Progress / evidence
T7 (delegated writer, direct):
- RED: with main code + V5 removed, `./mvnw -B test` failed at compile (configurations classes/InvalidLimitsException missing). Pre-existing 4 test files reviewed against spec and kept unchanged; added `ConfigurationsFlowTest` (real stack/DB: defaults, create then update with version bump, cross-field rule keeps stored values, tenant isolation/404, 405 on DELETE; cleans its `cfg-%` tenants in @AfterEach because MockMvc commits).
- GREEN: `./mvnw -B test` -> Tests run: 258, Failures: 0, Errors: 0, Skipped: 0 (baseline 211 + 47 new).
- Files: V5 migration; `configurations/{domain,repository,service,usecase,dto,controller}` (TenantSettings, TenantLimits, BillingConstants USD/America/Guayaquil, InvalidLimitsException, Get/Put use cases, requests/responses, 2 controllers); `GlobalExceptionHandler` maps InvalidLimitsException -> 400.
- API: `/api/v1/tenants/{tenantPublicId}/settings|limits` GET/PUT. Settings JSON: tenantPublicId, webhookUrl, notificationEmail, updatedAt, version. Limits JSON: tenantPublicId, currency, maxTransactionAmount, monthlyTransactionCountLimit, monthlyTransactionAmountLimit, updatedAt, version.
- Notes/deviations: count in PutTenantLimitsRequest is bound as BigDecimal (+@Digits fraction 0, @Min 1) because Jackson truncates 1.5 to 1 for Integer; entity re-validates amounts (>0, <=2 decimals, scale 2) and cross-field rule atomically. Webhook regex `https://[^\s/?#]+\S*`; email must be non-blank when present. Usecases are @Transactional.

## Next step
Module `transactions` (depends on gateways, apikeys and these limits).
