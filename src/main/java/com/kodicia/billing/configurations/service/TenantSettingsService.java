package com.kodicia.billing.configurations.service;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Tenant settings lookups; every access is scoped to the tenant resolved from its public id. */
@Service
public class TenantSettingsService {

	private final TenantSettingsRepository repository;
	private final TenantService tenantService;

	public TenantSettingsService(TenantSettingsRepository repository, TenantService tenantService) {
		this.repository = repository;
		this.tenantService = tenantService;
	}

	/** Resolves a tenant public id to its internal id; throws TenantNotFoundException if unknown. */
	public Long resolveTenantId(UUID tenantPublicId) {
		return tenantService.internalIdOf(tenantPublicId);
	}

	/** Settings of the tenant, empty when none were stored yet; throws TenantNotFoundException if the tenant is unknown. */
	public Optional<TenantSettings> find(UUID tenantPublicId) {
		return repository.findByTenantId(resolveTenantId(tenantPublicId));
	}

	public TenantSettings save(TenantSettings settings) {
		return repository.save(settings);
	}
}
