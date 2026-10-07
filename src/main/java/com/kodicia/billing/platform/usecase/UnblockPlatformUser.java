package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UnblockPlatformUser {

	private final PlatformUserService service;

	public UnblockPlatformUser(PlatformUserService service) {
		this.service = service;
	}

	/** Idempotent: saves only when the state actually changes. */
	public PlatformUser execute(UUID publicId) {
		PlatformUser user = service.findOrThrow(publicId);
		if (user.unblock()) {
			service.save(user);
		}
		return user;
	}
}
