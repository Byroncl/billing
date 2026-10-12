package com.kodicia.billing.tenantportal;

import com.kodicia.billing.users.domain.User;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A user of the caller's tenant as the portal shows it. Public ids only: never the password hash, the internal ids, the tenant
 * (it is always the caller's) or the version.
 */
@Schema(name = "PortalUser", description = "A user of the caller's own tenant.")
public record PortalUserResponse(UUID publicId, String email, String firstName, String lastName, String phone,
		String profilePhotoUrl, boolean active, boolean blocked, Instant lastLoginAt, Instant createdAt, Instant updatedAt,
		@Schema(description = "The names of the roles the user holds (sorted). Use `GET /api/v1/tenant/users/{publicId}/roles` "
				+ "for their public ids.", example = "[\"VIEWER\"]") List<String> roles) {

	public static PortalUserResponse from(User user, List<String> roleNames) {
		return new PortalUserResponse(user.getPublicId(), user.getEmail(), user.getFirstName(), user.getLastName(), user.getPhone(),
				user.getProfilePhotoUrl(), user.isActive(), user.isBlocked(), user.getLastLoginAt(), user.getCreatedAt(),
				user.getUpdatedAt(), roleNames);
	}
}
