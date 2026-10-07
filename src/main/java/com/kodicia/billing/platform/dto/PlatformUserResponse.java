package com.kodicia.billing.platform.dto;

import com.kodicia.billing.platform.domain.PlatformUser;
import java.time.Instant;
import java.util.UUID;

/** API view of a platform user. Never exposes the password hash or the internal numeric id. */
public record PlatformUserResponse(UUID publicId, String email, String firstName, String lastName, boolean active,
		boolean blocked, Instant lastLoginAt, Instant createdAt, Instant updatedAt, Long version) {

	public static PlatformUserResponse from(PlatformUser user) {
		return new PlatformUserResponse(user.getPublicId(), user.getEmail(), user.getFirstName(), user.getLastName(),
				user.isActive(), user.isBlocked(), user.getLastLoginAt(), user.getCreatedAt(), user.getUpdatedAt(),
				user.getVersion());
	}
}
