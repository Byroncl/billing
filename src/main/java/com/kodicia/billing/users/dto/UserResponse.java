package com.kodicia.billing.users.dto;

import com.kodicia.billing.users.domain.User;
import java.time.Instant;
import java.util.UUID;

/** API view of a user. Never exposes the password hash or the internal numeric ids. */
public record UserResponse(UUID publicId, UUID tenantPublicId, String email, String firstName, String lastName,
		String phone, String profilePhotoUrl, boolean active, boolean blocked, Instant emailVerifiedAt,
		Instant lastLoginAt, Instant createdAt, Instant updatedAt, Long version) {

	public static UserResponse from(UUID tenantPublicId, User user) {
		return new UserResponse(user.getPublicId(), tenantPublicId, user.getEmail(), user.getFirstName(),
				user.getLastName(), user.getPhone(), user.getProfilePhotoUrl(), user.isActive(), user.isBlocked(),
				user.getEmailVerifiedAt(), user.getLastLoginAt(), user.getCreatedAt(), user.getUpdatedAt(),
				user.getVersion());
	}
}
