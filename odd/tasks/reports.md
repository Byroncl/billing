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
- [ ] T16 Tenant-scoped reports: ReportsService (summary, timeseries, by-gateway, limits-usage), repository aggregate queries, merchant controller, optional V11 indexes, docs annotations, tests (route: delegated writer session dev-k; trigger: 2+ non-trivial files)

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
(pending)

## Next step
Phase R2 (admin reports across tenants, plus platform totals and active/blocked tenant counts) after platform-staff authentication; then the front.
