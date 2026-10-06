package com.kodicia.billing.users.usecase;

import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.service.UserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UpdateUser {

	private final UserService userService;

	public UpdateUser(UserService userService) {
		this.userService = userService;
	}

	/** Partial update: only non-null arguments are applied; a new email must be globally unique. */
	public User execute(UUID tenantPublicId, UUID publicId, String firstName, String lastName, String phone,
			String profilePhotoUrl, String email) {
		User user = userService.findOrThrow(tenantPublicId, publicId);
		if (email != null) {
			userService.assertEmailAvailableExcluding(email, publicId);
		}
		user.update(firstName, lastName, phone, profilePhotoUrl, email);
		return userService.save(user);
	}
}
