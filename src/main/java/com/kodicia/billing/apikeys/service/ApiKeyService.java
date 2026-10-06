package com.kodicia.billing.apikeys.service;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyNotFoundException;
import com.kodicia.billing.apikeys.dto.ApiKeyFilter;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.apikeys.repository.ApiKeySpecifications;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/** Shared API key domain logic reused by the use cases. Every lookup is scoped to the owning tenant. */
@Service
public class ApiKeyService {

	private final ApiKeyRepository repository;
	private final TenantService tenantService;

	public ApiKeyService(ApiKeyRepository repository, TenantService tenantService) {
		this.repository = repository;
		this.tenantService = tenantService;
	}

	/** Resolves a tenant public id to its internal id; throws TenantNotFoundException if unknown. */
	public Long resolveTenantId(UUID tenantPublicId) {
		return tenantService.internalIdOf(tenantPublicId);
	}

	/** Finds a key under its own tenant; a key of another tenant is reported as not found. */
	public ApiKey findOrThrow(UUID tenantPublicId, UUID publicId) {
		Long tenantId = resolveTenantId(tenantPublicId);
		return repository.findByPublicIdAndTenantId(publicId, tenantId)
				.orElseThrow(() -> new ApiKeyNotFoundException(publicId));
	}

	public Page<ApiKey> search(UUID tenantPublicId, ApiKeyFilter filter, Pageable pageable) {
		Long tenantId = resolveTenantId(tenantPublicId);
		return repository.findAll(ApiKeySpecifications.from(tenantId, filter), pageable);
	}

	public ApiKey save(ApiKey key) {
		return repository.save(key);
	}
}
