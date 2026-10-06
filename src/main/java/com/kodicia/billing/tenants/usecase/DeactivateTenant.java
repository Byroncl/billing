package com.kodicia.billing.tenants.usecase;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class DeactivateTenant {

	private final TenantService tenantService;

	public DeactivateTenant(TenantService tenantService) {
		this.tenantService = tenantService;
	}

	/** Idempotent: saves only when the state actually changes. */
	public Tenant execute(UUID id) {
		Tenant tenant = tenantService.findOrThrow(id);
		if (tenant.deactivate()) {
			tenantService.save(tenant);
		}
		return tenant;
	}
}
