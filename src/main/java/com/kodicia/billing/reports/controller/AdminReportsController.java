package com.kodicia.billing.reports.controller;

import com.kodicia.billing.reports.dto.ByGatewayResponse;
import com.kodicia.billing.reports.dto.ByTenantResponse;
import com.kodicia.billing.reports.dto.LimitsAlertsResponse;
import com.kodicia.billing.reports.dto.PlatformOverviewResponse;
import com.kodicia.billing.reports.dto.SummaryResponse;
import com.kodicia.billing.reports.dto.TimeseriesResponse;
import com.kodicia.billing.reports.service.AdminReportsService;
import com.kodicia.billing.reports.service.Granularity;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin API (platform bearer token, enforced by the platform filter for the whole {@code /api/v1/admin} prefix):
 * the same report numbers as the merchant reports, across all tenants.
 */
@Tag(name = "Admin reports", description = "Dashboard numbers across all tenants, computed by the server.")
@RestController
@RequestMapping("/api/v1/admin/reports")
public class AdminReportsController {

	private static final String RANGE = " Period: `from` (inclusive) and `to` (exclusive) are ISO-8601 instants; "
			+ "when omitted they default to the start and end of the current month in America/Guayaquil. "
			+ "`from` must be before `to` and the range at most 366 days, otherwise 400.";
	private static final String TENANT = " Without `tenantPublicId` the figures cover all tenants; with it, only that "
			+ "tenant (the same numbers as its merchant report; 404 when the tenant does not exist).";
	private static final String FROM = "Start of the period, inclusive (ISO-8601 instant). Default: start of the "
			+ "current Guayaquil month.";
	private static final String TO = "End of the period, exclusive (ISO-8601 instant). Default: start of next month "
			+ "in Guayaquil.";
	private static final String TENANT_ID = "Restrict the report to this tenant (its public id). Omit it for all "
			+ "tenants. Unknown tenant: 404.";

	private final AdminReportsService reports;

	public AdminReportsController(AdminReportsService reports) {
		this.reports = reports;
	}

	@GetMapping("/summary")
	@RequiresPermission("reports:read")
	@Operation(summary = "Summary of the period", description = "Count and USD amount per status (`pending` = every in-flight status: PENDING, QUEUED, AWAITING_PAYMENT; "
			+ "`approved`, `declined`, `failed`, `canceled`, `expired`), the total count, the approved amount, the approval rate and the average approved "
			+ "ticket." + TENANT + RANGE)
	public SummaryResponse summary(
			@Parameter(description = FROM, example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = TO, example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to,
			@Parameter(description = TENANT_ID) @RequestParam(required = false) UUID tenantPublicId) {
		ReportRange range = reports.range(from, to);
		return SummaryResponse.from(range.from(), range.to(), reports.summary(tenantPublicId, range));
	}

	@GetMapping("/timeseries")
	@RequiresPermission("reports:read")
	@Operation(summary = "Transactions per day or month", description = "Buckets in America/Guayaquil with the "
			+ "transaction count, approved count and approved USD amount. Empty buckets are included with zeros so "
			+ "charts have no gaps; at most 366 buckets (400 otherwise)." + TENANT + RANGE)
	public TimeseriesResponse timeseries(
			@Parameter(description = FROM, example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = TO, example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to,
			@Parameter(description = "Bucket size: `day` (default) or `month`.", example = "day") @RequestParam(
					required = false) String granularity,
			@Parameter(description = TENANT_ID) @RequestParam(required = false) UUID tenantPublicId) {
		Granularity g = Granularity.parse(granularity);
		ReportRange range = reports.range(from, to);
		return TimeseriesResponse.from(g, range.from(), range.to(), reports.timeseries(tenantPublicId, range, g));
	}

	@GetMapping("/by-gateway")
	@RequiresPermission("reports:read")
	@Operation(summary = "Summary grouped by gateway", description = "The same figures as the summary, one entry per "
			+ "gateway code that has transactions in the period (a gateway shared by several tenants is one entry)."
			+ TENANT + RANGE)
	public ByGatewayResponse byGateway(
			@Parameter(description = FROM, example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = TO, example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to,
			@Parameter(description = TENANT_ID) @RequestParam(required = false) UUID tenantPublicId) {
		ReportRange range = reports.range(from, to);
		return ByGatewayResponse.from(range.from(), range.to(), reports.byGateway(tenantPublicId, range));
	}

	@GetMapping("/by-tenant")
	@RequiresPermission("reports:read")
	@Operation(summary = "Ranking of tenants", description = "The top tenants of the period ordered by approved USD "
			+ "amount (descending) and then by name, with their count and amount per status, approved amount and "
			+ "approval rate. Only tenants with transactions in the period appear." + RANGE)
	public ByTenantResponse byTenant(
			@Parameter(description = FROM, example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = TO, example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to,
			@Parameter(description = "Maximum number of tenants, 1 to 100 (default 10); otherwise 400.", example = "10")
			@RequestParam(required = false) Integer limit) {
		ReportRange range = reports.range(from, to);
		int effective = limit == null ? AdminReportsService.DEFAULT_TENANT_LIMIT : limit;
		return ByTenantResponse.from(range.from(), range.to(), effective, reports.byTenant(range, effective));
	}

	@GetMapping("/overview")
	@RequiresPermission("reports:read")
	@Operation(summary = "Platform overview", description = "Tenants by flag (total, active, inactive, blocked), the "
			+ "current Guayaquil month's totals over all tenants (count, approved count and amount, approval rate), "
			+ "today's count and approved amount, and the number of transactions still in flight (PENDING, QUEUED, AWAITING_PAYMENT) for more than "
			+ "`kodicia.outbox.reconcile-after-minutes`, a health signal for stuck charges. Takes no parameters.")
	public PlatformOverviewResponse overview() {
		return PlatformOverviewResponse.from(reports.overview());
	}

	@GetMapping("/limits-alerts")
	@RequiresPermission("reports:read")
	@Operation(summary = "Tenants close to or over their monthly limits", description = "Tenants that have a monthly "
			+ "limit configured and whose usage of the monthly transaction count or amount in the current Guayaquil "
			+ "month is at least `threshold` percent. Each entry carries the same `monthlyCount` and `monthlyAmount` "
			+ "blocks as the merchant limits-usage report. In-flight (PENDING, QUEUED, AWAITING_PAYMENT) and APPROVED transactions count, as when a charge "
			+ "is checked against the limits. Ordered by the highest percentage first, then by name.")
	public LimitsAlertsResponse limitsAlerts(
			@Parameter(description = "Minimum percentage used, integer 1 to 200 (default 80); otherwise 400.",
					example = "80") @RequestParam(required = false) Integer threshold,
			@Parameter(description = "Maximum number of tenants returned, 1 to 200 (default 50); otherwise 400. "
					+ "`totalAlerts` always reports how many tenants reached the threshold.", example = "50")
			@RequestParam(required = false) Integer limit) {
		return LimitsAlertsResponse.from(reports.limitsAlerts(
				threshold == null ? AdminReportsService.DEFAULT_THRESHOLD : threshold,
				limit == null ? AdminReportsService.DEFAULT_ALERT_LIMIT : limit));
	}
}
