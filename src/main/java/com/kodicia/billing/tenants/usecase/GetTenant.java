package com.kodicia.billing.tenants.usecase;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetTenant {

	private final TenantService tenantService;

	public GetTenant(TenantService tenantService) {
		this.tenantService = tenantService;
	}

	public Tenant execute(UUID id) {
		return tenantService.findOrThrow(id);
	}
}
