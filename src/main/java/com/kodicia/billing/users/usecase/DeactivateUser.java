package com.kodicia.billing.users.usecase;

import com.kodicia.billing.roles.service.LastTenantOwnerGuard;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.service.UserService;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DeactivateUser {

	private final UserService userService;
	private final LastTenantOwnerGuard lastOwner;

	public DeactivateUser(UserService userService, LastTenantOwnerGuard lastOwner) {
		this.userService = userService;
		this.lastOwner = lastOwner;
	}

	/**
	 * Idempotent: saves only when the state actually changes. The last ACTIVE OWNER of the tenant cannot be deactivated (409): the user
	 * row is locked first, then the guard decides (and takes the OWNER role lock only for an owner), all in this transaction.
	 */
	@Transactional
	public User execute(UUID tenantPublicId, UUID publicId) {
		User user = userService.findForUpdateOrThrow(tenantPublicId, publicId);
		if (user.isActive()) {
			lastOwner.protect(user.getId(), user.getTenantId());
		}
		if (user.deactivate()) {
			userService.save(user);
		}
		return user;
	}
}
