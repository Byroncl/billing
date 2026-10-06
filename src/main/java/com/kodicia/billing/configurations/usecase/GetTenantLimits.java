package com.kodicia.billing.configurations.usecase;

import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.service.TenantLimitsService;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetTenantLimits {

	private final TenantLimitsService service;

	public GetTenantLimits(TenantLimitsService service) {
		this.service = service;
	}

	public Optional<TenantLimits> execute(UUID tenantPublicId) {
		return service.find(tenantPublicId);
	}
}
