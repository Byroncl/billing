package com.kodicia.billing.reports.domain;

import java.util.UUID;

/** One tenant of the cross-tenant ranking with its {@link Summary} for the period. Public id only. */
public record TenantSummary(UUID tenantPublicId, String tenantName, String tenantSlug, Summary summary) {
}
