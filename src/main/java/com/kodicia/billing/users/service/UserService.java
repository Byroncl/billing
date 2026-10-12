package com.kodicia.billing.users.service;

import com.kodicia.billing.tenants.service.TenantService;
import com.kodicia.billing.users.domain.DuplicateUserEmailException;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.domain.UserNotFoundException;
import com.kodicia.billing.users.dto.UserFilter;
import com.kodicia.billing.users.repository.UserRepository;
import com.kodicia.billing.users.repository.UserSpecifications;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Shared user domain logic reused by the use cases. Every lookup is scoped to the owning tenant. */
@Service
public class UserService {

	private final UserRepository repository;
	private final TenantService tenantService;
	private final PasswordEncoder passwordEncoder;

	public UserService(UserRepository repository, TenantService tenantService, PasswordEncoder passwordEncoder) {
		this.repository = repository;
		this.tenantService = tenantService;
		this.passwordEncoder = passwordEncoder;
	}

	/** Resolves a tenant public id to its internal id; throws TenantNotFoundException if unknown. */
	public Long resolveTenantId(UUID tenantPublicId) {
		return tenantService.internalIdOf(tenantPublicId);
	}

	/** Finds a user under its own tenant; a user of another tenant is reported as not found. */
	public User findOrThrow(UUID tenantPublicId, UUID publicId) {
		Long tenantId = resolveTenantId(tenantPublicId);
		return repository.findByPublicIdAndTenantId(publicId, tenantId)
				.orElseThrow(() -> new UserNotFoundException(publicId));
	}

	/**
	 * The same, with the user's row locked until the transaction ends (the caller must be in one): used by the operations that
	 * can reduce the tenant's active OWNERs, see {@code LastTenantOwnerGuard}.
	 */
	public User findForUpdateOrThrow(UUID tenantPublicId, UUID publicId) {
		Long tenantId = resolveTenantId(tenantPublicId);
		return repository.findByPublicIdAndTenantIdForUpdate(publicId, tenantId)
				.orElseThrow(() -> new UserNotFoundException(publicId));
	}

	public Page<User> search(UUID tenantPublicId, UserFilter filter, Pageable pageable) {
		Long tenantId = resolveTenantId(tenantPublicId);
		return repository.findAll(UserSpecifications.from(tenantId, filter), pageable);
	}

	public void assertEmailAvailable(String email) {
		if (repository.existsByEmail(email)) {
			throw new DuplicateUserEmailException(email);
		}
	}

	public void assertEmailAvailableExcluding(String email, UUID publicId) {
		if (repository.existsByEmailAndPublicIdNot(email, publicId)) {
			throw new DuplicateUserEmailException(email);
		}
	}

	/** BCrypt hash of the raw password. */
	public String hashPassword(String rawPassword) {
		return passwordEncoder.encode(rawPassword);
	}

	public User save(User user) {
		return repository.save(user);
	}
}
