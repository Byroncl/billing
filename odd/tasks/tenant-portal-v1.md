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
- [ ] T2 Last-OWNER rule for tenant users; tenant admins manage their own users/roles from the portal (permission-guarded, audited).
- [x] T3 CORS (per-tenant allowedOrigins) and refresh token for the portal. Stateless refresh token (derived signing key, rotation, session limit, password fingerprint), no migration. Route: delegated writer.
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

