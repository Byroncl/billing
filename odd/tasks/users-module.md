# Feature: users-module

Locator: `odd/tasks/users-module.md` · Engram topic: `odd/users-module/tasks` (mirror pending: Engram session registration fails)

## Objective
Second module of kodicia-billing. A user is a person belonging to one tenant (a customer's staff who will use the dashboard). Kodicia's own platform team is NOT in this table (decided with the user).

## Roadmap order
tenants (done) -> users -> apikeys -> gateways -> transactions -> configurations. Roles and permissions will be separate modules later, linked through a join table; therefore `users` has NO role column.

## Constraints
- Same stack and layering as tenants: controller, usecase, service, domain, repository, dto. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`.
- Artifacts in English. No commits (not a git repo). No deletion endpoint: disabling is `is_active=false`; `is_blocked` is a separate platform flag.
- Schema owned by Flyway; new table goes in `V2__create_users.sql` (V1 stays the tenants table).
- Passwords: BCrypt hash only, never returned by the API, never logged.

## Model (table `users`)
id BIGINT identity PK (internal) · public_id UUID unique (only id exposed) · tenant_id BIGINT NOT NULL FK -> tenants(id), indexed · email VARCHAR(255) unique GLOBALLY (login is by email) · password_hash VARCHAR(255) NOT NULL · first_name, last_name VARCHAR(100) NOT NULL · phone VARCHAR(30) NULL · profile_photo_url VARCHAR(500) NULL · is_active BOOLEAN default true · is_blocked BOOLEAN default false · email_verified_at TIMESTAMPTZ NULL · last_login_at TIMESTAMPTZ NULL · created_at, updated_at TIMESTAMPTZ NOT NULL · version BIGINT (optimistic lock).

## Tasks
- [x] T4 Users module: migration V2, domain, repository, service, use cases (create, get, list with filters, update, activate/deactivate, block/unblock), controller/DTOs nested under `/api/v1/tenants/{tenantPublicId}/users`, BCrypt via spring-security-crypto, tests (route: delegated writer, dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green (baseline 58 tests).
- Test-first: RED observed before implementation.
- Response never contains password or numeric id.

## Progress / evidence
- T4 RED: tests written first (use cases, UserService, controller, repository, TenantService lookup); `./mvnw -B test` -> COMPILATION ERROR / BUILD FAILURE (users.* packages and TenantService.internalIdOf absent; ~378 error lines). pom change (spring-security-crypto, version managed by Boot parent) made as part of GREEN.
- T4 GREEN: `./mvnw -B test` -> Tests run: 114, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (users: controller 24, use cases 11, service 5, repository 14; tenants service lookup 2 new; previous 58 unchanged; context 1). One test-only fix: in the global-email repository test, existsByEmail assertions run before the failing flush (session is unusable after a constraint violation).
- T4 files: pom.xml (+spring-security-crypto); db/migration/V2__create_users.sql; shared/{PageRequests, PageResponse, PasswordConfig} new, GlobalExceptionHandler modified (+404 UserNotFound, +409 DuplicateUserEmail); tenants/service/TenantService (+internalIdOf(UUID)); users/{controller/UserController, usecase/{Create,Get,List,Update,Activate,Deactivate,Block,Unblock}User, service/UserService, domain/{User, UserNotFoundException, DuplicateUserEmailException}, repository/{UserRepository, UserSpecifications}, dto/{CreateUserRequest, UpdateUserRequest, UserResponse, UserFilter, UserPageRequests}}; tests under src/test/java/.../users/{usecase,service,controller,repository} and tenants/service/TenantServiceLookupTest.
- T4 API: base `/api/v1/tenants/{tenantPublicId}/users`; POST (201 + Location), GET /{publicId}, GET list, PATCH /{publicId}, POST /{publicId}/{activate|deactivate|block|unblock}; DELETE -> 405; no password endpoint. Response fields: publicId, tenantPublicId, email, firstName, lastName, phone, profilePhotoUrl, active, blocked, emailVerifiedAt, lastLoginAt, createdAt, updatedAt, version. Create body: email, password (8..72 chars and <=72 UTF-8 bytes), firstName, lastName, phone?, profilePhotoUrl?. List params: active, blocked, name (first OR last, contains, case-insensitive), email, createdFrom, createdTo, page, size (default 20, 1..100), sort (firstName,lastName,email,createdAt,updatedAt; default createdAt,desc; id tie-breaker). Envelope: content,page,size,totalElements,totalPages.
- T4 deviations/notes: tenants dto/TenantPageRequests, TenantPageResponse and TenantSpecifications were NOT refactored onto the new shared PageRequests/PageResponse (outside allowed surface; small duplication remains, candidate for a later cleanup). Added a UTF-8 72-byte check on the password (BCrypt limit) beyond the char-based @Size. CreateUserRequest.toString omits the password. Email is stored as given (no lowercase normalization, same as tenants). Race between uniqueness check and insert surfaces as 500 (same as tenants; DB unique constraint still protects). Risk tier: medium (password handling touches security, no auth flow yet).

## Next step
Module `apikeys`.
