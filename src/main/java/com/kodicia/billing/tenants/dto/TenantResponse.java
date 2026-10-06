package com.kodicia.billing.tenants.dto;

import com.kodicia.billing.tenants.domain.Tenant;
import java.time.Instant;
import java.util.UUID;

/** API view of a tenant. Exposes only the public id, never the internal numeric id. */
public record TenantResponse(UUID publicId, String name, String slug, String description, String profilePhotoUrl,
		String email, boolean active, boolean blocked, Instant createdAt, Instant updatedAt, Long version) {

	public static TenantResponse from(Tenant tenant) {
		return new TenantResponse(tenant.getPublicId(), tenant.getName(), tenant.getSlug(), tenant.getDescription(),
				tenant.getProfilePhotoUrl(), tenant.getEmail(), tenant.isActive(), tenant.isBlocked(),
				tenant.getCreatedAt(),
				tenant.getUpdatedAt(), tenant.getVersion());
	}
}
