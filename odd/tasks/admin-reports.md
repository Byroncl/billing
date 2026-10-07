# Feature: admin-reports

Locator: `odd/tasks/admin-reports.md` · Engram topic: `odd/admin-reports/tasks` (mirror pending: orchestrator session cannot write to Engram)

## Objective
Phase R2 of `odd/tasks/reports.md`: the same computed numbers, but for Kodicia staff across ALL tenants, for the future dashboard front (which only renders them). Protected by the platform access token (T17). Reuses `ReportsService` from T16.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Real RED first. Artifacts in English. Do not commit. USD only, Guayaquil buckets (reuse `DayOffset`, `ReportRange`, `BillingConstants`).
- Aggregation in SQL/JPQL (GROUP BY), never by loading rows into memory; assert statement counts as T16 did.
- The T16 repository requires a tenant id because a nullable `:tenantId is null` filter breaks PostgreSQL parameter typing. Do NOT use that pattern: build separate JPQL strings (with and without the tenant condition) or a small dynamic query, and keep bind parameters out of expressions repeated in SELECT and GROUP BY (inline constant offsets as T16 does).
- Migration only if indexes are needed (next free version; likely an index on `transactions (created_at, status)` for cross-tenant scans; justify it in the evidence).
- The existing merchant reports and their tests must keep passing unchanged.

## API (platform token required; new protected prefix `/api/v1/admin`)
Add `/api/v1/admin` to `PlatformAuthenticationFilter.PROTECTED_PREFIXES` (single constant); tenant-kind tokens get 403, API keys and missing tokens get 401, same strict path matching and bypass tests as the other prefixes. All under `/api/v1/admin/reports`, all GET, common params `from`, `to` (same rules and defaults as T16: current Guayaquil month, max 366 days).
1. `/summary?tenantPublicId=` optional: same payload as the merchant summary, platform-wide when no tenant is given, one tenant when given (unknown tenant -> 404).
2. `/timeseries?granularity=day|month&tenantPublicId=`: same payload as the merchant timeseries (zero-filled buckets, 366-bucket cap).
3. `/by-gateway?tenantPublicId=`: same as the merchant by-gateway.
4. `/by-tenant?limit=10`: ranking of tenants for the period: `tenantPublicId`, `tenantName`, `tenantSlug`, per-status counts and amounts, `approvedAmount`, `approvalRate`, ordered by `approvedAmount` desc then name; `limit` 1..100 (default 10); only tenants with rows in the period.
5. `/overview` (no period params): `tenants` {total, active, inactive, blocked}, the CURRENT Guayaquil month platform totals (`totalCount`, `approvedCount`, `approvedAmount`, `approvalRate`) and today's (Guayaquil day) `todayCount`, `todayApprovedAmount`, and `pendingOlderThanMinutes` count of transactions still PENDING for more than `kodicia.outbox.reconcile-after-minutes` (a health signal for stuck charges).
6. `/limits-alerts?threshold=80`: tenants whose CURRENT-month `percentUsed` for the monthly count OR the monthly amount is at least `threshold` (integer 1..200, default 80): `tenantPublicId`, `tenantName`, `monthlyCount`/`monthlyAmount` blocks exactly as the merchant `limits-usage`; only tenants that have a limit configured; ordered by the highest percent desc. Computed with grouped queries, not one query per tenant (no N+1: assert statement counts).
No internal ids anywhere. Errors RFC 7807. Document everything in the Scalar `admin` group (`@Tag("Admin reports")`, `@Operation`, parameter descriptions) with BearerAuth already applied there; update docs tests.

## Tasks
- [x] T21 Admin reports: repository queries without nullable filters, service methods, `/api/v1/admin/reports` controller, protected prefix, optional index migration, docs annotations, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green in the REAL tree.
- Tests with fixtures over several tenants, statuses, gateways, days and a Guayaquil month boundary: platform totals equal the sum of the per-tenant numbers; the `tenantPublicId` filter equals the merchant report of that tenant for the same data (cross-check test); by-tenant ordering, limit and approvalRate null cases; overview counts (tenants by flag, today vs month, pending-older-than); limits-alerts threshold boundaries (79.99 vs 80), tenants without limits excluded, ordering; statement counts are constant regardless of the number of tenants (add a test with many tenants); platform token required, tenant token 403, API key 401, deactivated platform user 401; bypass variants of `/api/v1/admin`; docs list the paths in the admin group only.

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/reports/**
- src/main/java/com/kodicia/billing/transactions/repository/TransactionReportRepository.java
- src/main/java/com/kodicia/billing/tenants/repository/**
- src/main/java/com/kodicia/billing/configurations/repository/**
- src/main/java/com/kodicia/billing/auth/PlatformAuthenticationFilter.java
- src/main/java/com/kodicia/billing/docs/**
- src/main/resources/db/migration/ (one new file, only if an index is justified)
- src/test/java/com/kodicia/billing/reports/**
- src/test/java/com/kodicia/billing/transactions/**
- src/test/java/com/kodicia/billing/auth/**
- src/test/java/com/kodicia/billing/docs/**
- odd/tasks/admin-reports.md

## Progress / evidence
### T21 (done, uncommitted; delegated writer, route: delegated, trigger: 2+ non-trivial files)
- RED: all T21 tests written first (repository, service, API, auth, docs); `./mvnw -B test` before any T21 main code: `COMPILATION ERROR`, 132 error lines (missing `AdminReportsService`, `TransactionReportRepository.rankTenants/limitUsageAtOrAbove/...AllTenants/countPendingCreatedBefore`, `TenantRepository.FlagCounts`, domain records). Behavioural RED of the auth/docs tests was masked by the compile failure.
- GREEN: targeted run 84 tests green, then full `./mvnw -B test`: 1064 tests, 0 failures, BUILD SUCCESS (baseline 1004 + 60 new: AdminReportsRepositoryTest 12, AdminReportsServiceTest 20, AdminReportsApiTest 15, AdminReportsAuthTest 9, AdminReportsApiDocsTest 4). H2 only; no Docker.
- Files: main `reports/controller/AdminReportsController`, `reports/service/AdminReportsService`, `reports/domain/{TenantSummary,PlatformOverview,TenantLimitsAlert,LimitsAlerts}`, `reports/dto/{ByTenantResponse,PlatformOverviewResponse,LimitsAlertsResponse}`; modified `ReportsService` (shaping helpers made package-visible: `buildTimeseries`, `groupByGateway`, `countUsage`, `amountUsage`, `summarize`; behaviour unchanged), `TransactionReportRepository` (6 new queries), `TenantRepository.countFlags`, `PlatformAuthenticationFilter.PROTECTED_PREFIXES` (+`/api/v1/admin`), `ProblemResponsesCustomizer` (404 documented for ops with a `tenantPublicId` query param), migration `V14__admin_reports_indexes.sql`. Tests: new `transactions/AdminReports{TestSupport,RepositoryTest,ServiceTest,ApiTest}`, `auth/AdminReportsAuthTest`, `docs/AdminReportsApiDocsTest`.
- Existing tests changed: `PlatformAuthenticationFilterTest.ADMIN_PREFIXES` gains `/api/v1/admin` (the test asserts the constant equals the list; all bypass variants, 401/403 loops then run for the new prefix too); `ReportsApiDocsTest` admin check narrowed from `/reports/` to `/merchant/reports/` (the admin group now legitimately documents `/api/v1/admin/reports/*`; merchant reports must still be absent from it).
- API (all GET, platform token; `from`/`to` as T16: default current Guayaquil month, from<to, max 366 days -> 400): `/api/v1/admin/reports/summary|timeseries|by-gateway` (+ optional `tenantPublicId` UUID: unknown 404, malformed 400; JSON byte-identical to the merchant report of that tenant; `granularity=day|month` on timeseries); `/by-tenant?limit=10` (1..100, else 400; body `{from,to,limit,tenants:[{tenantPublicId,tenantName,tenantSlug,pending,approved,declined,failed,totalCount,approvedAmount,approvalRate}]}`, ordered approvedAmount desc, name, internal id; only tenants with rows); `/overview` (flat: `tenants{total,active,inactive,blocked}`, `periodStart`, `periodEnd`, `totalCount`, `approvedCount`, `approvedAmount`, `approvalRate`, `todayCount`, `todayApprovedAmount`, `pendingOlderThanMinutes`, `pendingThresholdMinutes`; PENDING strictly older than `kodicia.outbox.reconcile-after-minutes`, any period); `/limits-alerts?threshold=80&limit=50` (threshold 1..200, limit 1..200, else 400; body `{periodStart,periodEnd,threshold,totalAlerts,alerts:[{tenantPublicId,tenantName,monthlyCount,monthlyAmount}]}`; blocks identical to merchant limits-usage; PENDING+APPROVED like `LimitsEnforcer`).
- Statement counts (Hibernate Statistics, identical for 2 vs 17 tenants): summary 1, summary with tenantPublicId 2 (tenant lookup + aggregate), timeseries 1, by-gateway 1, by-tenant 1, limits-alerts 1, overview 4 (tenant flags, month, today, stale pending).
- Migration V14: `CREATE INDEX idx_transactions_created_at_status ON transactions (created_at, status)`. Every existing transactions index leads with `tenant_id`, so tenant-less range scans (platform summary/timeseries/by-gateway/by-tenant/overview/limits-alerts, pending-older-than) could use none; plain column list valid on H2 and PostgreSQL.
- Choices where the spec was silent: `limits-alerts` got a `limit` param (default 50, max 200) plus `totalAlerts` so the response is bounded; the DB filters alerting tenants in HAVING with the exact integer form of "rounded percent >= threshold" (`used*20000 >= (threshold*200-1)*limit`, HALF_UP-equivalent, bound inlined as a long), and Java sorts (percent desc = max of the two, then name, then public id) and truncates; `by-tenant` exposes `limit` and no average ticket; `pendingThresholdMinutes` added to the overview; `/by-gateway` platform-wide merges tenants sharing a catalog gateway code into one entry; `kodicia.outbox.reconcile-after-minutes` injected with `@Value` (default 10) to keep reports decoupled from the outbox package.
- PostgreSQL assumptions (NOT run; T18 pending): no nullable `:x is null` filters (separate JPQL strings); no bind parameter in expressions repeated in SELECT/GROUP BY (day offset and HAVING bound are inlined long literals); `extract(epoch ...)`/`floor` as in T16; `group by` lists every non-aggregated selected column; `order by sum(case ...) desc` repeats the select expression; HAVING mixes `count(t) * 20000 >= <long> * <integer column>` and `coalesce(sum(amount),0) * 20000 >= <long> * <numeric column>` (numeric/bigint arithmetic); `left join ... on` with status IN literals and a created_at range via bind parameters; `count(t)` over a left join counts only matched rows. T18 should EXPLAIN limits-alerts and by-tenant on PostgreSQL.

## Next step
T18 PostgreSQL verification (it will also check the cross-tenant queries and the day bucketing); then refresh tokens, roles/permissions, CORS for the dashboard origin; the real gateway adapters (the user); widget; front.
