package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import org.springframework.stereotype.Component;

@Component
public class CreatePlatformUser {

	private final PlatformUserService service;

	public CreatePlatformUser(PlatformUserService service) {
		this.service = service;
	}

	/** Creates an active platform user; the email is normalized and must be unique. */
	public PlatformUser execute(String email, String password, String firstName, String lastName) {
		String normalized = PlatformUserService.normalizeEmail(email);
		service.assertEmailAvailable(normalized);
		return service.save(PlatformUser.create(normalized, service.hashPassword(password), firstName, lastName));
	}
}
