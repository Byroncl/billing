package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.domain.SelfLockoutException;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class DeactivatePlatformUser {

	private final PlatformUserService service;

	public DeactivatePlatformUser(PlatformUserService service) {
		this.service = service;
	}

	/**
	 * Idempotent. A caller can never deactivate itself (409), so the platform cannot lock itself out. The check
	 * runs before the lookup so it does not depend on the target existing.
	 */
	public PlatformUser execute(UUID callerPublicId, UUID publicId) {
		if (publicId.equals(callerPublicId)) {
			throw new SelfLockoutException();
		}
		PlatformUser user = service.findOrThrow(publicId);
		if (user.deactivate()) {
			service.save(user);
		}
		return user;
	}
}
