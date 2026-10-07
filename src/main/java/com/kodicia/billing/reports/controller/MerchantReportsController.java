package com.kodicia.billing.reports.controller;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import com.kodicia.billing.reports.dto.ByGatewayResponse;
import com.kodicia.billing.reports.dto.LimitsUsageResponse;
import com.kodicia.billing.reports.dto.SummaryResponse;
import com.kodicia.billing.reports.dto.TimeseriesResponse;
import com.kodicia.billing.reports.service.Granularity;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.reports.service.ReportsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Merchant API (X-API-Key, scope transactions:read): reports of the authenticated tenant only. */
@Tag(name = "Reports", description = "Dashboard numbers computed by the server for the tenant's transactions.")
@RestController
@RequestMapping("/api/v1/merchant/reports")
public class MerchantReportsController {

	private static final String RANGE = " Period: `from` (inclusive) and `to` (exclusive) are ISO-8601 instants; "
			+ "when omitted they default to the start and end of the current month in America/Guayaquil. "
			+ "`from` must be before `to` and the range at most 366 days, otherwise 400.";

	private final ReportsService reports;

	public MerchantReportsController(ReportsService reports) {
		this.reports = reports;
	}

	@GetMapping("/summary")
	@Operation(summary = "Summary of the period", description = "Count and USD amount per status (`pending` = every in-flight status: PENDING, QUEUED, AWAITING_PAYMENT; "
			+ "`approved`, `declined`, `failed`, `canceled`, `expired`), the total count, the approved amount, the approval rate and the average approved "
			+ "ticket." + RANGE)
	public SummaryResponse summary(
			@Parameter(description = "Start of the period, inclusive (ISO-8601 instant). Default: start of the current "
					+ "Guayaquil month.", example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = "End of the period, exclusive (ISO-8601 instant). Default: start of next month "
					+ "in Guayaquil.", example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		ReportRange range = reports.range(from, to);
		return SummaryResponse.from(range.from(), range.to(), reports.summary(tenantId, range));
	}

	@GetMapping("/timeseries")
	@Operation(summary = "Transactions per day or month", description = "Buckets in America/Guayaquil with the "
			+ "transaction count, approved count and approved USD amount. Empty buckets are included with zeros so "
			+ "charts have no gaps; at most 366 buckets (400 otherwise)." + RANGE)
	public TimeseriesResponse timeseries(
			@Parameter(description = "Start of the period, inclusive (ISO-8601 instant). Default: start of the current "
					+ "Guayaquil month.", example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = "End of the period, exclusive (ISO-8601 instant). Default: start of next month "
					+ "in Guayaquil.", example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to,
			@Parameter(description = "Bucket size: `day` (default) or `month`.", example = "day") @RequestParam(
					required = false) String granularity) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		Granularity g = Granularity.parse(granularity);
		ReportRange range = reports.range(from, to);
		return TimeseriesResponse.from(g, range.from(), range.to(), reports.timeseries(tenantId, range, g));
	}

	@GetMapping("/by-gateway")
	@Operation(summary = "Summary grouped by gateway", description = "The same figures as the summary, one entry per "
			+ "gateway code that has transactions in the period." + RANGE)
	public ByGatewayResponse byGateway(
			@Parameter(description = "Start of the period, inclusive (ISO-8601 instant). Default: start of the current "
					+ "Guayaquil month.", example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = "End of the period, exclusive (ISO-8601 instant). Default: start of next month "
					+ "in Guayaquil.", example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		ReportRange range = reports.range(from, to);
		return ByGatewayResponse.from(range.from(), range.to(), reports.byGateway(tenantId, range));
	}

	@GetMapping("/limits-usage")
	@Operation(summary = "Usage of the monthly limits", description = "For the current Guayaquil month: the tenant's "
			+ "configured limit (null when not configured), what was used, what remains and the percentage used, for "
			+ "the monthly transaction count and the monthly amount, plus the per-transaction maximum. In-flight (PENDING, QUEUED, "
			+ "AWAITING_PAYMENT) and APPROVED transactions count, as when a charge is checked against the limits. Takes no parameters.")
	public LimitsUsageResponse limitsUsage() {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		return LimitsUsageResponse.from(reports.limitsUsage(tenantId));
	}
}
