package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.reports.dto.SummaryResponse;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.reports.service.ReportsService;
import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant portal (tenant bearer token, TENANT permission {@code reports:read}): the same summary as the merchant API, through
 * the same service, always for the tenant of the live user row (no tenant parameter exists).
 */
@Tag(name = "Reports", description = "Dashboard numbers computed by the server for the tenant's transactions.")
@RestController
@RequestMapping("/api/v1/tenant/reports")
public class TenantReportsController {

	private final ReportsService reports;

	public TenantReportsController(ReportsService reports) {
		this.reports = reports;
	}

	@RequiresPermission("reports:read")
	@GetMapping("/summary")
	@Operation(summary = "Summary of the period", description = "Count and USD amount per status (`pending` = every in-flight status: "
			+ "PENDING, QUEUED, AWAITING_PAYMENT; `approved`, `declined`, `failed`, `canceled`, `expired`), the total count, the "
			+ "approved amount, the approval rate and the average approved ticket, for the caller's own tenant. Period: `from` "
			+ "(inclusive) and `to` (exclusive) are ISO-8601 instants; when omitted they default to the start and end of the "
			+ "current month in America/Guayaquil. `from` must be before `to` and the range at most 366 days, otherwise 400.")
	public SummaryResponse summary(
			@Parameter(description = "Start of the period, inclusive (ISO-8601 instant). Default: start of the current "
					+ "Guayaquil month.", example = "2026-02-01T05:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = "End of the period, exclusive (ISO-8601 instant). Default: start of next month "
					+ "in Guayaquil.", example = "2026-03-01T05:00:00Z") @RequestParam(required = false) Instant to) {
		Long tenantId = TenantContext.require().tenantId();
		ReportRange range = reports.range(from, to);
		return SummaryResponse.from(range.from(), range.to(), reports.summary(tenantId, range));
	}
}
