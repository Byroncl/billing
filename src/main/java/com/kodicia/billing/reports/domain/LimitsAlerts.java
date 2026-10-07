package com.kodicia.billing.reports.domain;

import java.time.Instant;
import java.util.List;

/** Tenants at or above {@code threshold} percent of a monthly limit in {@code [periodStart, periodEnd)}. */
public record LimitsAlerts(Instant periodStart, Instant periodEnd, int threshold, long totalAlerts,
		List<TenantLimitsAlert> alerts) {
}
