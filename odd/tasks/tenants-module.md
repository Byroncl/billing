# Feature: tenants-module

Locator: `odd/tasks/tenants-module.md` · Engram topic: `odd/tenants-module/tasks`

## Objective
First module of kodicia-billing (payment gateway provider). A tenant is a Kodicia customer that will later get gateways enabled and API keys.

## Roadmap order (agreed with user)
tenants -> users -> apikeys -> gateways -> transactions -> configurations

## Constraints
- Spring Boot 4.1.1, Java 21, Maven (`./mvnw`), JDK at `~/.local/jdk/jdk-21*` (export JAVA_HOME).
- Layered structure per module: controller, usecase, service, domain, repository, dto (adapter only for gateways).
- Artifacts (code, comments, tests) in English.
- Project is not a git repo: no work-unit commits yet.
- Schema is owned by Flyway SQL (`ddl-auto=validate`, never Hibernate-generated). Migration rule: while no real database exists, `V1` may be rewritten in place; from the first real deployment `V1` is frozen and every change goes in a new `V2`, `V3`...

## Scope (T1)
Package `com.kodicia.billing.tenants`. Tenant: id (UUID), name, slug (unique), status (ACTIVE|SUSPENDED), createdAt, updatedAt.
Use cases: create, get by id, list, update name, suspend, activate.
REST: `/api/v1/tenants`. Errors as RFC 7807 ProblemDetail (404 not found, 409 duplicate slug, 400 validation).
Flyway migration `V1__create_tenants.sql`. Main DB = PostgreSQL via env vars; tests = H2.

## Tasks
- [x] T1 Tenants module: domain, repository, use cases, controller/DTOs, migration, error handling, tests (route: delegated writer; trigger: 2+ non-trivial files)

- [x] T2 Tenant schema v2 (accepted user change): `id` BIGINT identity PK (internal, FK target); `public_id` UUID unique (only id exposed in API); `name`; `slug` unique; `description`; `profile_photo_url`; `email` unique; `is_active` boolean (replaces status enum); `created_at`/`updated_at`/`deleted_at` TIMESTAMPTZ; `version` (optimistic lock). V1 edited in place (never deployed). Soft delete via DELETE endpoint. (route: delegated writer, dev-k; trigger: 2+ non-trivial files)

- [x] T3 (accepted user change): no deletion at all. Remove DELETE endpoint, DeleteTenant use case and `deleted_at`/soft-delete filtering (slug/email are no longer reserved by deleted rows). Disabling = `is_active=false`. Add `is_blocked` BOOLEAN NOT NULL DEFAULT FALSE as a separate flag. Endpoints: create, get, list (filters + pagination + sorting), PATCH, POST activate/deactivate (replaces suspend), POST block/unblock. V1 edited in place. (route: delegated writer, dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw test` green, with unit tests (use cases), web slice tests (controller), repository test.
- Test-first: RED observed before implementation (runner: `./mvnw test`).

## Progress / evidence
- T1 RED: tests written first; `./mvnw -B test` -> COMPILATION ERROR / BUILD FAILURE (main classes absent: tenants.domain, usecase, controller, repository, shared.GlobalExceptionHandler).
- T1 GREEN: `./mvnw -B test` -> Tests run: 21, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (controller 10, use cases 8, repository 2, context 1).
- Files: src/main/java/com/kodicia/billing/tenants/{controller,usecase,service,domain,repository,dto}/*, shared/GlobalExceptionHandler.java, db/migration/V1__create_tenants.sql, application.properties (PostgreSQL via DB_URL/DB_USERNAME/DB_PASSWORD), src/test/resources/application.properties (H2 PostgreSQL mode), tests under src/test/java/.../tenants/{usecase,controller,repository}.
- Deviations: Spring Boot is 4.1.1 (not 3): test imports are org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest, ...data.jpa.test.autoconfigure.DataJpaTest, ...jdbc.test.autoconfigure.AutoConfigureTestDatabase. Tenant id is application-assigned (UUID.randomUUID in Tenant.create). GlobalExceptionHandler extends ResponseEntityExceptionHandler so 400 validation errors are ProblemDetail. Extra endpoints: PATCH /{id}, POST /{id}/suspend, POST /{id}/activate. RED was a compile failure, not stub-based test failures.

- T2 RED: tests updated/added first; `./mvnw -B test` -> COMPILATION ERROR (missing DuplicateEmailException, UpdateTenant, DeleteTenant, new Tenant.create signature, getPublicId/isActive/softDelete/update, new repository methods).
- T2 GREEN: `./mvnw -B test` -> Tests run: 37, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (controller 17, use cases 13, repository 6, context 1).
- T2 files: V1__create_tenants.sql (edited in place); tenants/domain/{Tenant (modified), DuplicateEmailException (new), TenantStatus (deleted)}; tenants/dto/{CreateTenantRequest, TenantResponse modified; UpdateTenantRequest new; UpdateTenantNameRequest deleted}; tenants/usecase/{CreateTenant modified; UpdateTenant, DeleteTenant new; UpdateTenantName deleted}; tenants/service/TenantService, tenants/repository/TenantRepository, tenants/controller/TenantController, shared/GlobalExceptionHandler modified; the three test classes updated.
- T2 notes: Routes use `{publicId}`; the response exposes `publicId` and never the numeric id. `description` maps to `columnDefinition = "text"` (validated on H2 only; PostgreSQL validation unverified). Slug is not patchable. T2 risk tier: medium. (Soft delete from T2 was removed in T3.)

- T3 RED: tests updated/added first (state use cases, block/unblock, idempotency, no-DELETE, list filters/pagination/sort); `./mvnw -B test` -> COMPILATION ERROR / BUILD FAILURE (102 missing-symbol errors: TenantFilter, TenantSpecifications, BlockTenant, DeactivateTenant, UnblockTenant, Tenant.block/deactivate/isBlocked, findByPublicId, ListTenants.execute(filter, pageable)).
- T3 GREEN: `./mvnw -B test` -> Tests run: 58, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (controller 23, use cases 17, repository 17, context 1).
- T3 files: V1__create_tenants.sql (is_blocked added, deleted_at removed); tenants/domain/Tenant; dto/{TenantResponse modified; TenantFilter, TenantPageResponse, TenantPageRequests new}; repository/{TenantRepository modified, TenantSpecifications new}; service/TenantService; usecase/{ActivateTenant, ListTenants modified; DeactivateTenant, BlockTenant, UnblockTenant new; DeleteTenant, SuspendTenant deleted}; controller/TenantController; shared/{GlobalExceptionHandler modified, InvalidQueryException new}; three test classes updated.
- T3 decisions: JSON fields and query params are `active` / `blocked`. No-op state calls (activate on active, etc.) do not change updatedAt, do not save and do not bump @Version; domain methods return whether state changed. List params: active, blocked, name, email, slug, createdFrom, createdTo (inclusive, ISO-8601 instants), page (0-based, default 0), size (default 20, 1..100), sort `field[,asc|desc]` (default createdAt,desc; whitelist name, slug, email, createdAt, updatedAt; internal id tie-breaker). Envelope: content, page, size, totalElements, totalPages. DELETE /api/v1/tenants/{publicId} -> 405. An empty `sort=` falls back to the default (Spring treats empty as missing). Risk tier: medium.

## Next step
Module `users`.
