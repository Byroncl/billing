package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.service.UserRoleAdminService;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class CreatePlatformUser {

	private final PlatformUserService service;
	private final UserRoleAdminService roles;

	public CreatePlatformUser(PlatformUserService service, UserRoleAdminService roles) {
		this.service = service;
		this.roles = roles;
	}

	/**
	 * Creates an active platform user; the email is normalized and must be unique. The roles are the given role public ids
	 * ({@code null} means the default {@code READ_ONLY}, an empty list means none). They are validated BEFORE the user is saved
	 * (an unknown id or a TENANT role rejects the whole creation with 422) and assigned in the SAME transaction as the user.
	 */
	@Transactional
	public PlatformUser execute(String email, String password, String firstName, String lastName, List<UUID> roleIds) {
		String normalized = PlatformUserService.normalizeEmail(email);
		service.assertEmailAvailable(normalized);
		List<Role> assigned = roles.resolveForNewPlatformUser(roleIds);
		PlatformUser saved = service.save(PlatformUser.create(normalized, service.hashPassword(password), firstName, lastName));
		roles.assignToNewPlatformUser(saved.getId(), assigned);
		return saved;
	}
}
