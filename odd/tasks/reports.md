# Feature: reports

Locator: `odd/tasks/reports.md` · Engram topic: `odd/reports/tasks` (mirror pending: orchestrator session cannot write to Engram)

## Objective
Backend endpoints that compute the numbers a dashboard needs, so the future front only renders them (the user: "endpoints de backend para despues consumirlo desde el front"). Computed in the database, not in the browser. Phase R1 (this spec): tenant-scoped reports on the merchant API (authenticated by API key). Phase R2 (later, NOT in this task): the same computation layer exposed for Kodicia staff across all tenants, only after platform-staff authentication exists, because those are financial data and the admin endpoints are currently open.

## Constraints
- Same conventions. JDK via `export JAVA_HOME=$(echo ~/.local/jdk/jdk-21*)`, `./mvnw -B test`. Baseline: the suite after T15 (dev-k reports the number). Real RED first. Artifacts in English. Do not commit.
- Schema: at most `V11__reports_indexes.sql` (indexes only, e.g. `transactions (tenant_id, status, created_at)` and `(tenant_id, gateway ...)` if useful; justify each in the evidence). No new tables, no new dependencies.
- USD only, Ecuador only. Day and month buckets are computed in `America/Guayaquil` (`BillingConstants`), never UTC. Reuse `MonthWindow` for the current month.
- Design the computation as a `ReportsService` (no web types) so phase R2 can reuse it with an optional tenant filter. Controllers are thin.
- Aggregation must happen in SQL/JPQL (GROUP BY), not by loading rows into memory. It must work on H2 (tests) and PostgreSQL (production); anything dialect-specific (day bucketing in a timezone) must be verified on H2 and the PostgreSQL assumption written down in the evidence, since PostgreSQL is not available in tests.

## API (merchant API, header `X-API-Key`, scope `transactions:read`, tenant derived from the key; allowedIps rules already apply)
All under `/api/v1/merchant/reports`. Common params `from`, `to` (inclusive-exclusive ISO-8601 instants, default: current month in Guayaquil, max range 366 days, `from < to`, otherwise 400).
1. `GET /summary`: for the period: per status (PENDING, APPROVED, DECLINED, FAILED) `count` and `amount` (USD, scale 2); `totalCount`; `approvedAmount`; `approvalRate` = approved / (approved + declined + failed) by count, null when the denominator is 0; `averageApprovedTicket` (null when no approved).
2. `GET /timeseries?granularity=day|month`: buckets in Guayaquil with `bucketStart` (ISO local date), `count`, `approvedCount`, `approvedAmount`; empty buckets are included with zeros so charts have no gaps; max 366 buckets (400 otherwise).
3. `GET /by-gateway`: the summary grouped by `gatewayCode`.
4. `GET /limits-usage`: the CURRENT Guayaquil month, no params: for the tenant's configured limits (nullable) `limit`, `used`, `remaining`, `percentUsed` for monthly count and monthly amount, plus `maxTransactionAmount`; `used` counts PENDING + APPROVED exactly like `LimitsEnforcer` (share the code or add a test proving they agree).
Responses: numbers as JSON numbers with 2 decimals for amounts, no internal ids, nothing about other tenants. 401/403/400 behavior as the rest of the merchant API. Document all four in the Scalar `merchant` group (`@Tag`, `@Operation`, parameter descriptions) and update the docs tests.

## Tasks
- [x] T16 Tenant-scoped reports: ReportsService (summary, timeseries, by-gateway, limits-usage), repository aggregate queries, merchant controller, optional V11 indexes, docs annotations, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

## Acceptance
- `./mvnw -B test` green in the REAL tree.
- Tests with fixtures spanning several statuses, gateways, days, a month boundary in Guayaquil (a transaction at 04:30Z on the 1st is still the previous month locally) and a second tenant: counts and sums are exact; approvalRate and averageApprovedTicket math (including null cases); empty buckets present; tenant isolation (other tenant's rows never counted); range validation (from>=to, >366 days, bad granularity); scope required (403 without `transactions:read`); `limits-usage` agrees with `LimitsEnforcer`; amounts keep 2 decimals; no N+1 / in-memory aggregation (assert query count or inspect the repository methods).

## Allowed edit surfaces
- src/main/java/com/kodicia/billing/reports/**
- src/main/java/com/kodicia/billing/transactions/repository/**
- src/main/java/com/kodicia/billing/transactions/service/LimitsEnforcer.java (only if sharing the usage computation)
- src/main/java/com/kodicia/billing/docs/**
- src/main/resources/db/migration/V11__reports_indexes.sql
- src/test/java/com/kodicia/billing/reports/**
- src/test/java/com/kodicia/billing/transactions/**
- src/test/java/com/kodicia/billing/docs/**
- odd/tasks/reports.md

## Progress / evidence
### T16 (delegated writer dev-k)
- RED (before any T16 main code): all T16 tests written first; `./mvnw -B test` failed at test-compile with `package com.kodicia.billing.reports.service does not exist`, `reports.domain does not exist`, `cannot find symbol TransactionReportRepository` (ReportRangeTest, ReportsServiceTest, TransactionReportRepositoryTest). Controller/API/docs tests could not run yet (no endpoints).
- GREEN: `./mvnw -B test` in the real tree: Tests run: 860, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (809 baseline + 51 new: ReportRangeTest 8, TransactionReportRepositoryTest 6, ReportsServiceTest 17, MerchantReportsApiTest 16, ReportsApiDocsTest 4). Existing LimitsEnforcerTest and ApiDocsTest unchanged and green.
- Files created: reports/{controller/MerchantReportsController, service/{ReportsService,ReportRange,Granularity,DayOffset}, domain/{Summary,StatusTotal,GatewaySummary,Bucket,LimitsUsage}, dto/{SummaryResponse,StatusTotalResponse,ByGatewayResponse,TimeseriesResponse,LimitsUsageResponse}}; transactions/repository/TransactionReportRepository; db/migration/V11__reports_indexes.sql; tests: transactions/{ReportsTestSupport,TransactionReportRepositoryTest,ReportsServiceTest,MerchantReportsApiTest}, reports/ReportRangeTest, docs/ReportsApiDocsTest. Modified: transactions/service/LimitsEnforcer (added `Usage` record, `usage(tenantId)`, `currentWindow()`; `check` behaviour unchanged, now shares the private count/sum helpers).
- API (header X-API-Key, scope `transactions:read`, all GET under `/api/v1/merchant/reports`): `from`/`to` ISO-8601 instants, inclusive-exclusive, each missing bound defaults to the matching bound of the current Guayaquil month, 400 ProblemDetail when from >= to, range > 366 days, unparsable instant.
  - `/summary`: `from,to,pending/approved/declined/failed{count,amount},totalCount,approvedAmount,approvalRate (fraction, 4 decimals, null if approved+declined+failed=0),averageApprovedTicket (2 decimals, null if no approved)`.
  - `/timeseries?granularity=day|month` (default day, case-insensitive, else 400): `granularity,from,to,buckets[{bucketStart (local ISO date; first of month for month), count, approvedCount, approvedAmount}]`, empty buckets zero-filled, first/last bucket partial (only rows inside [from,to)), more than 366 buckets is 400 (a 366-day range starting mid-day touches 367 days).
  - `/by-gateway`: `from,to,gateways[{gatewayCode, same figures as summary}]`, ordered by code, only gateways with rows.
  - `/limits-usage`: `periodStart,periodEnd,maxTransactionAmount,monthlyCount{limit,used,remaining,percentUsed},monthlyAmount{limit,used,remaining,percentUsed}`; limit-derived fields null when unconfigured; remaining clamped at 0; percentUsed 2 decimals, may exceed 100; `used` = PENDING+APPROVED via `LimitsEnforcer.usage` (shared code; a test also proves it agrees with `check`).
  - 401 without key, 403 without the scope (checked before the other validation). No ids in any response.
- Bucketing: `TransactionReportRepository.dailyTotals` groups by `floor((extract(epoch from created_at) + offsetSeconds) / 86400)` = local epoch day, offset = constant UTC offset of America/Guayaquil over the range (`DayOffset`, which refuses a zone whose offset changes inside the range); month granularity rolls the (at most 366) daily aggregate rows up in Java. Zero-fill and ratios are Java over aggregate rows only. Money: SUM in SQL, BigDecimal scale 2. Tests assert 1 JDBC statement per report and 0 entity loads (Hibernate Statistics).
- PostgreSQL assumption (NOT run; only H2 available): `EXTRACT(EPOCH FROM timestamptz)` returns the UTC epoch as numeric/double, `floor(x / 86400)` is valid, and the offset is inlined as a numeric literal (a bind parameter repeated in SELECT and GROUP BY fails on PostgreSQL). Hibernate 7 renders `extract(epoch ...)`/`floor` portably; verified only on H2 in PostgreSQL mode.
- V11 indexes (valid on H2 and PostgreSQL): `(tenant_id, status, created_at)` for summary, timeseries and limits-usage (status IN); `(tenant_id, tenant_gateway_id, created_at)` for by-gateway.
- Deviations/notes: tenant filter is mandatory in the repository for now (the `:tenantId is null` trick breaks on PostgreSQL parameter typing); the R2 admin variant should add its own query or make the filter dynamic. Report integration tests live in the `transactions` test package because `TransactionsTestSupport` is package-private. `percentUsed` and `approvalRate` formats are my choice (spec silent): percentage with 2 decimals, fraction with 4. No new API-key scope: existing `transactions:read` used per spec.

## Next step
Phase R2 (admin reports across tenants, plus platform totals and active/blocked tenant counts) after platform-staff authentication; then the front.
