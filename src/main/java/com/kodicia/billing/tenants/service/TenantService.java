package com.kodicia.billing.tenants.service;

import com.kodicia.billing.tenants.domain.DuplicateEmailException;
import com.kodicia.billing.tenants.domain.DuplicateSlugException;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.tenants.dto.TenantFilter;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.tenants.repository.TenantSpecifications;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/** Shared tenant domain logic reused by the use cases. */
@Service
public class TenantService {

	private final TenantRepository repository;

	public TenantService(TenantRepository repository) {
		this.repository = repository;
	}

	/** Finds a tenant by its public id. */
	public Tenant findOrThrow(UUID id) {
		return repository.findByPublicId(id).orElseThrow(() -> new TenantNotFoundException(id));
	}

	/** Resolves a tenant public id to its internal id (for other modules); 404 if unknown. */
	public Long internalIdOf(UUID publicId) {
		return findOrThrow(publicId).getId();
	}

	public Page<Tenant> search(TenantFilter filter, Pageable pageable) {
		return repository.findAll(TenantSpecifications.from(filter), pageable);
	}

	public void assertSlugAvailable(String slug) {
		if (repository.existsBySlug(slug)) {
			throw new DuplicateSlugException(slug);
		}
	}

	public void assertEmailAvailable(String email) {
		if (repository.existsByEmail(email)) {
			throw new DuplicateEmailException(email);
		}
	}

	public void assertEmailAvailableExcluding(String email, UUID publicId) {
		if (repository.existsByEmailAndPublicIdNot(email, publicId)) {
			throw new DuplicateEmailException(email);
		}
	}

	public Tenant save(Tenant tenant) {
		return repository.save(tenant);
	}
}
