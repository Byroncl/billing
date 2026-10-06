package com.kodicia.billing.users.usecase;

import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.service.UserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class BlockUser {

	private final UserService userService;

	public BlockUser(UserService userService) {
		this.userService = userService;
	}

	/** Idempotent: saves only when the state actually changes. */
	public User execute(UUID tenantPublicId, UUID publicId) {
		User user = userService.findOrThrow(tenantPublicId, publicId);
		if (user.block()) {
			userService.save(user);
		}
		return user;
	}
}
