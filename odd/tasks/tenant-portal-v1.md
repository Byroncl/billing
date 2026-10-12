# Tenant portal v1

Branch: `feat/tenant-portal-v1` (from main 38bc35e). Local commits only; no push, no merge.

## Objective
Extend the tenant portal (`/api/v1/tenant/**`) with refunds, self-service user/role management with a last-OWNER rule, and CORS plus refresh tokens.

## Constraints
- No new Flyway migrations (devKo2 owns V31/V32); stop and ask if schema changes are needed.
- Do not touch webhook delivery logs or admin_audit_log refusal codes.
- Conventional commits, no AI attribution, one work-unit commit per task with tests and docs.
- e2e docker harness is shared: `docker ps -a --filter name=kodicia-e2e` must be empty before running it.

## Tasks
- [x] T1 T35b-tenant: tenant refund endpoints guarded by TenantPermissionGuard, reusing RefundService, plus e2e scenario in dev-tools/e2e. Route: delegated writer. (Needed V31, authorized by the orchestrator: widens ck_refunds_requested_by_kind with TENANT_USER.)
- [x] T2 Last-OWNER rule for tenant users; tenant admins manage their own users/roles from the portal (permission-guarded). Decision (coordinator): option 2, no migration, NO audit rows; every change and refused attempt is logged (structured line) and counted instead. Route: delegated writer.
- [x] T3 CORS (per-tenant allowedOrigins) and refresh token for the portal. Stateless refresh token (derived signing key, rotation, session limit, password fingerprint), no migration. Route: delegated writer.
- [ ] T4 (follow-up, start ONLY after devKo2's V32/V33 branch is merged) Tenant-actor audit rows: `admin_audit_log` with nullable `platform_user_id` + `actor_tenant_user_id` + CHECK exactly one actor; log and counter of T2 stay as the interim trail. Needs a migration: stop and ask first.
- [ ] T5 (follow-up, needs a migration) Refresh token revocation and reuse detection: a `refresh_tokens` table (jti hash, user, family, revoked_at, replaced_by) and a logout endpoint; the stateless T3 design cannot revoke one token or detect reuse.

## Progress / evidence
### T1 evidence (uncommitted in the working tree; the parent commits)
- Route: delegated writer (2+ non-trivial files plus a migration). Risk tier: high (new migration, permission boundary, requester identity in idempotency scope).
- RED: with only `RequesterKind.TENANT_USER` added, `RefundSchemaTest` + `TenantRefundApiTest` ran 23 with 4 failures and 5 errors (404 on the missing endpoints, CHECK violation `ck_refunds_requested_by_kind`). GREEN after V31 and `TenantRefundController`: 23 run, 0 failures.
- GREEN: roles, transactions, docs, ops and auth test packages on H2: 1506 run, 0 failures. PostgreSQL (`PgTenantRefundApiTest`, `PgRefundSchemaTest`, `PgAdminRefundApiTest`, `PgTenantPermissionEnforcementHttpTest`, `PgTenantPortalHttpTest`): 68 run, 0 failures.
- e2e: `scenario14-tenant-refunds.sh` PASS (twice); scenarios 11 and 13 still PASS on the same stack. The full `run-e2e.sh` was not run (only the bash scenarios 11, 13, 14).
- Files: V31 migration, `RequesterKind`, `TenantRefundController`, `AdminRefundResponse`/`AdminRefundController` docs, `OpenApiConfig` tenant text, tests above, `odd/HANDOFF.md` section "Refunds (tenant portal)", e2e scenario 14 and `run-e2e.sh`, e2e README.
- Full default suite (`./mvnw -o -B test`): 2856 run, 0 failures, 0 errors, 1 skipped (the opt-in live Payphone test). Full postgres group (`./mvnw -o -B test -Dgroups=postgres -DexcludedGroups=`): 1124 run, 0 failures. `PgSchemaTest` now expects 31 migrations (V31 added).
- Commit: pending (parent).


### T2 and T3 evidence (uncommitted in the working tree; the parent commits)
- Routes: delegated writer for both (2+ non-trivial files each); risk tier high (authentication tokens, permission boundaries, concurrency locks).
- T3 RED: `TenantRefreshHttpTest` + `TenantCorsHttpTest` ran 16 with 7 failures and 6 errors (no refresh token in the login answer, 404 on `/refresh`, preflight 401 and 200, no CORS headers); `RefreshTokenServiceTest` did not compile (class absent). GREEN: `RefreshTokenServiceTest` 8, `TenantRefreshHttpTest` 8, `TenantCorsHttpTest` 8, plus `LoginFlowTest`, `TenantAuthenticationFilterTest`, `TenantPortalDocsTest` unchanged and green.
- T2 RED: `LastOwnerRuleTest`, `LastOwnerConcurrencyTest`, `TenantUserManagementHttpTest` ran 19 with 17 failures and 1 error (404 on the portal endpoints; the sole owner could be demoted or deactivated; without the lock two simultaneous demotions both answered 200 and an optimistic-lock error appeared). GREEN: 7 + 2 + 10 pass.
- Existing tests changed because behaviour legitimately changed: `roles/UserRoleApiTest.tenantUserGetAndPutWithGlobalAndOwnTenantRoles` (a second owner first, the last-OWNER rule), `users/usecase/UserUseCasesTest` (the guard and the locking lookup), `docs/AuthApiDocsTest` (the refresh endpoint and the two new login fields).
- Combined tree: default suite `./mvnw -o -B test` 2901 run, 0 failures, 0 errors, 1 skipped (the opt-in live Payphone test); postgres group `./mvnw -o -B test -Dgroups=postgres -DexcludedGroups=` 1159 run, 0 failures, 0 errors. (A first run failed 8 + 11 tests because `LastOwnerConcurrencyTest` left committed audit rows; it now deletes them.)
- e2e on the real stack: scenarios 15 and 16 PASS (after a 429 retry helper for the per-address auth limiter), scenarios 12, 13 and 14 still PASS; stack cleaned up (`docker ps -a --filter name=kodicia-e2e` empty).
- Files per task are listed in the hand-off report; `odd/HANDOFF.md`, `odd/tasks/tenant-portal-v1.md`, `dev-tools/e2e/run-e2e.sh`, `dev-tools/e2e/README.md` and `src/main/java/com/kodicia/billing/shared/GlobalExceptionHandler.java` hold hunks of both tasks (split with `git add -p`).
- Review fixes (T2): the empty `try/finally` in `TenantUserManagement.create` was removed; the OWNER-protection read in `change` and `replaceRoles` now happens inside one transaction after the target's user-row lock (RED: `LastOwnerConcurrencyTest.aNonOwnersChangeWaitsForAPendingOwnerGrantAndThenSeesTheOwnerAndIsRefused` answered 200 instead of 403 before the fix; GREEN after). Suites re-run, see the report.
