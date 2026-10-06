package com.kodicia.billing.tenants.usecase;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UpdateTenant {

	private final TenantService tenantService;

	public UpdateTenant(TenantService tenantService) {
		this.tenantService = tenantService;
	}

	/** Partial update: only non-null arguments are applied; a new email must be unique. */
	public Tenant execute(UUID publicId, String name, String description, String profilePhotoUrl, String email) {
		Tenant tenant = tenantService.findOrThrow(publicId);
		if (email != null) {
			tenantService.assertEmailAvailableExcluding(email, publicId);
		}
		tenant.update(name, description, profilePhotoUrl, email);
		return tenantService.save(tenant);
	}
}
