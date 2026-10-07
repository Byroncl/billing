package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.domain.SelfLockoutException;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class BlockPlatformUser {

	private final PlatformUserService service;

	public BlockPlatformUser(PlatformUserService service) {
		this.service = service;
	}

	/** Idempotent. A caller can never block itself (409), so the platform cannot lock itself out. */
	public PlatformUser execute(UUID callerPublicId, UUID publicId) {
		if (publicId.equals(callerPublicId)) {
			throw new SelfLockoutException();
		}
		PlatformUser user = service.findOrThrow(publicId);
		if (user.block()) {
			service.save(user);
		}
		return user;
	}
}
