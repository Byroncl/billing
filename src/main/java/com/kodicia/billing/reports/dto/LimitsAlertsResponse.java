package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.LimitsAlerts;
import com.kodicia.billing.reports.domain.TenantLimitsAlert;
import com.kodicia.billing.reports.dto.LimitsUsageResponse.AmountUsageResponse;
import com.kodicia.billing.reports.dto.LimitsUsageResponse.CountUsageResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Tenants whose usage of a monthly limit in the current Guayaquil month reached the threshold. "
		+ "Only in-flight (PENDING, QUEUED, AWAITING_PAYMENT) and APPROVED transactions count, exactly as when a charge is checked against the limits.")
public record LimitsAlertsResponse(
		@Schema(description = "Start of the current month (inclusive).") Instant periodStart,
		@Schema(description = "End of the current month (exclusive).") Instant periodEnd,
		@Schema(description = "The percentage a tenant must have reached (request's `threshold`).", example = "80") int threshold,
		@Schema(description = "Number of tenants at or above the threshold, which may exceed the size of `alerts`.", example = "4") long totalAlerts,
		@Schema(description = "Alerting tenants, highest percentage first (ties by name), at most `limit`.") List<TenantAlert> alerts) {

	@Schema(name = "TenantLimitsAlert", description = "A tenant at or above the threshold; the two blocks are those of "
			+ "the merchant limits-usage report.")
	public record TenantAlert(
			@Schema(description = "Public identifier of the tenant.", example = "7c9e6679-7425-40de-944b-e07fc1f90ae7") UUID tenantPublicId,
			@Schema(description = "Tenant name.", example = "Acme") String tenantName,
			CountUsageResponse monthlyCount, AmountUsageResponse monthlyAmount) {

		static TenantAlert from(TenantLimitsAlert a) {
			return new TenantAlert(a.tenantPublicId(), a.tenantName(),
					new CountUsageResponse(a.monthlyCount().limit(), a.monthlyCount().used(),
							a.monthlyCount().remaining(), a.monthlyCount().percentUsed()),
					new AmountUsageResponse(a.monthlyAmount().limit(), a.monthlyAmount().used(),
							a.monthlyAmount().remaining(), a.monthlyAmount().percentUsed(), a.monthlyAmount().refunded()));
		}
	}

	public static LimitsAlertsResponse from(LimitsAlerts a) {
		return new LimitsAlertsResponse(a.periodStart(), a.periodEnd(), a.threshold(), a.totalAlerts(),
				a.alerts().stream().map(TenantAlert::from).toList());
	}
}
