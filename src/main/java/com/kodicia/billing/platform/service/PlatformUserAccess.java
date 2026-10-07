package com.kodicia.billing.platform.service;

import com.kodicia.billing.auth.PlatformUserLookup;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Per-request liveness check used by the protection filter: one existence query, never cached. */
@Component
class PlatformUserAccess implements PlatformUserLookup {

	private final PlatformUserRepository repository;

	PlatformUserAccess(PlatformUserRepository repository) {
		this.repository = repository;
	}

	@Override
	public boolean isActiveAndNotBlocked(UUID publicId) {
		return publicId != null && repository.existsByPublicIdAndActiveTrueAndBlockedFalse(publicId);
	}
}
