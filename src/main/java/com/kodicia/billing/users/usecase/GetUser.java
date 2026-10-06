package com.kodicia.billing.users.usecase;

import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.service.UserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetUser {

	private final UserService userService;

	public GetUser(UserService userService) {
		this.userService = userService;
	}

	public User execute(UUID tenantPublicId, UUID publicId) {
		return userService.findOrThrow(tenantPublicId, publicId);
	}
}
