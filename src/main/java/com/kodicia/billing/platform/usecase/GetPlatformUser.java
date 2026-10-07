package com.kodicia.billing.platform.usecase;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class GetPlatformUser {

	private final PlatformUserService service;

	public GetPlatformUser(PlatformUserService service) {
		this.service = service;
	}

	public PlatformUser execute(UUID publicId) {
		return service.findOrThrow(publicId);
	}
}
