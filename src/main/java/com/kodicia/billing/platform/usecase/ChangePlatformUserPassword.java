package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ChangePlatformUserPassword {

	private final PlatformUserService service;

	public ChangePlatformUserPassword(PlatformUserService service) {
		this.service = service;
	}

	/**
	 * Replaces the hash (any platform user may reset any password). Tokens already issued stay valid until they
	 * expire: only deactivating or blocking the user revokes them immediately.
	 */
	public void execute(UUID publicId, String newPassword) {
		PlatformUser user = service.findOrThrow(publicId);
		user.changePasswordHash(service.hashPassword(newPassword));
		service.save(user);
	}
}
