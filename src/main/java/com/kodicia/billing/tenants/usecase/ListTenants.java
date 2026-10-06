package com.kodicia.billing.tenants.usecase;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.service.TenantService;
import com.kodicia.billing.tenants.dto.TenantFilter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

@Component
public class ListTenants {

	private final TenantService tenantService;

	public ListTenants(TenantService tenantService) {
		this.tenantService = tenantService;
	}

	public Page<Tenant> execute(TenantFilter filter, Pageable pageable) {
		return tenantService.search(filter, pageable);
	}
}
