package com.kodicia.billing.tenants.usecase;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.service.TenantService;

import org.springframework.stereotype.Component;

@Component
public class CreateTenant {

	private final TenantService tenantService;

	public CreateTenant(TenantService tenantService) {
		this.tenantService = tenantService;
	}

	public Tenant execute(String name, String slug, String description, String profilePhotoUrl, String email) {
		tenantService.assertSlugAvailable(slug);
		tenantService.assertEmailAvailable(email);
		return tenantService.save(Tenant.create(name, slug, description, profilePhotoUrl, email));
	}
}
