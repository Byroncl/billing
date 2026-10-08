package com.kodicia.billing.platform.dto;

import com.kodicia.billing.platform.domain.PlatformUser;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API view of a platform user. Never exposes the password hash or the internal numeric id. */
public record PlatformUserResponse(UUID publicId, String email, String firstName, String lastName, boolean active,
		boolean blocked, Instant lastLoginAt, Instant createdAt, Instant updatedAt, Long version,
		@Schema(description = "The names of the roles the user holds (sorted); the permissions of the roles decide what it can do. "
				+ "Use `GET /api/v1/platform-users/{publicId}/roles` for their public ids.",
				example = "[\"READ_ONLY\"]") List<String> roles) {

	public static PlatformUserResponse from(PlatformUser user, List<String> roleNames) {
		return new PlatformUserResponse(user.getPublicId(), user.getEmail(), user.getFirstName(), user.getLastName(),
				user.isActive(), user.isBlocked(), user.getLastLoginAt(), user.getCreatedAt(), user.getUpdatedAt(),
				user.getVersion(), roleNames);
	}
}
