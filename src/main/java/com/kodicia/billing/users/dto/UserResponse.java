package com.kodicia.billing.users.dto;

import com.kodicia.billing.users.domain.User;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API view of a user. Never exposes the password hash or the internal numeric ids. */
public record UserResponse(UUID publicId, UUID tenantPublicId, String email, String firstName, String lastName,
		String phone, String profilePhotoUrl, boolean active, boolean blocked, Instant emailVerifiedAt,
		Instant lastLoginAt, Instant createdAt, Instant updatedAt, Long version,
		@Schema(description = "The names of the roles the user holds (sorted). Use "
				+ "`GET /api/v1/tenants/{tenantPublicId}/users/{userPublicId}/roles` for their public ids.",
				example = "[\"VIEWER\"]") List<String> roles) {

	public static UserResponse from(UUID tenantPublicId, User user, List<String> roleNames) {
		return new UserResponse(user.getPublicId(), tenantPublicId, user.getEmail(), user.getFirstName(),
				user.getLastName(), user.getPhone(), user.getProfilePhotoUrl(), user.isActive(), user.isBlocked(),
				user.getEmailVerifiedAt(), user.getLastLoginAt(), user.getCreatedAt(), user.getUpdatedAt(),
				user.getVersion(), roleNames);
	}
}
