package com.kodicia.billing.tenants.usecase;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UnblockTenant {

	private final TenantService tenantService;

	public UnblockTenant(TenantService tenantService) {
		this.tenantService = tenantService;
	}

	/** Idempotent: saves only when the state actually changes. */
	public Tenant execute(UUID id) {
		Tenant tenant = tenantService.findOrThrow(id);
		if (tenant.unblock()) {
			tenantService.save(tenant);
		}
		return tenant;
	}
}
