package com.kodicia.billing.reports.domain;

import com.kodicia.billing.reports.domain.LimitsUsage.AmountUsage;
import com.kodicia.billing.reports.domain.LimitsUsage.CountUsage;
import java.util.UUID;

/** A tenant whose current-month usage reached the alert threshold; the blocks are those of the merchant report. */
public record TenantLimitsAlert(UUID tenantPublicId, String tenantName, CountUsage monthlyCount,
		AmountUsage monthlyAmount) {
}
