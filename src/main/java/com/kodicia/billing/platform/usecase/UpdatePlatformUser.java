package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UpdatePlatformUser {

	private final PlatformUserService service;

	public UpdatePlatformUser(PlatformUserService service) {
		this.service = service;
	}

	/** Partial update of the names: only non-null arguments are applied. */
	public PlatformUser execute(UUID publicId, String firstName, String lastName) {
		PlatformUser user = service.findOrThrow(publicId);
		user.update(firstName, lastName);
		return service.save(user);
	}
}
