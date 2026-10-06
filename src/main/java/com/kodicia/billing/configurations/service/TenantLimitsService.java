package com.kodicia.billing.configurations.service;

import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.repository.TenantLimitsRepository;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Tenant limits lookups; every access is scoped to the tenant resolved from its public id. */
@Service
public class TenantLimitsService {

	private final TenantLimitsRepository repository;
	private final TenantService tenantService;

	public TenantLimitsService(TenantLimitsRepository repository, TenantService tenantService) {
		this.repository = repository;
		this.tenantService = tenantService;
	}

	/** Resolves a tenant public id to its internal id; throws TenantNotFoundException if unknown. */
	public Long resolveTenantId(UUID tenantPublicId) {
		return tenantService.internalIdOf(tenantPublicId);
	}

	/** Limits of the tenant, empty when none were stored yet; throws TenantNotFoundException if the tenant is unknown. */
	public Optional<TenantLimits> find(UUID tenantPublicId) {
		return repository.findByTenantId(resolveTenantId(tenantPublicId));
	}

	public TenantLimits save(TenantLimits limits) {
		return repository.save(limits);
	}
}
