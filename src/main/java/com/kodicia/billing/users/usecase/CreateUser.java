package com.kodicia.billing.users.usecase;

import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.service.UserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class CreateUser {

	private final UserService userService;

	public CreateUser(UserService userService) {
		this.userService = userService;
	}

	/** Creates an active user under the tenant (404 if unknown); email must be globally unique. */
	public User execute(UUID tenantPublicId, String email, String password, String firstName, String lastName,
			String phone, String profilePhotoUrl) {
		Long tenantId = userService.resolveTenantId(tenantPublicId);
		userService.assertEmailAvailable(email);
		String hash = userService.hashPassword(password);
		return userService.save(User.create(tenantId, email, hash, firstName, lastName, phone, profilePhotoUrl));
	}
}
