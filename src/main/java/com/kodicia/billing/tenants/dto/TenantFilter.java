package com.kodicia.billing.tenants.dto;

import java.time.Instant;

/** Optional, combinable (AND) listing filters. Text filters are case-insensitive "contains". */
public record TenantFilter(Boolean active, Boolean blocked, String name, String email, String slug,
		Instant createdFrom, Instant createdTo) {
}
