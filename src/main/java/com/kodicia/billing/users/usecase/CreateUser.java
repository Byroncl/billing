package com.kodicia.billing.users.usecase;

import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.service.UserRoleAdminService;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.service.UserService;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class CreateUser {

	private final UserService userService;
	private final UserRoleAdminService roles;

	public CreateUser(UserService userService, UserRoleAdminService roles) {
		this.userService = userService;
		this.roles = roles;
	}

	/**
	 * Creates an active user under the tenant (404 if unknown); email must be globally unique. The roles are the given role
	 * public ids ({@code null} means the default {@code VIEWER}, an empty list means none); they are validated against the
	 * tenant BEFORE the user is saved (an invalid id rejects the whole creation with 422) and assigned in the SAME transaction.
	 */
	@Transactional
	public User execute(UUID tenantPublicId, String email, String password, String firstName, String lastName,
			String phone, String profilePhotoUrl, List<UUID> roleIds) {
		Long tenantId = userService.resolveTenantId(tenantPublicId);
		userService.assertEmailAvailable(email);
		List<Role> assigned = roles.resolveForNewTenantUser(tenantId, roleIds);
		String hash = userService.hashPassword(password);
		User saved = userService.save(User.create(tenantId, email, hash, firstName, lastName, phone, profilePhotoUrl));
		roles.assignToNewTenantUser(saved.getId(), assigned);
		return saved;
	}
}
