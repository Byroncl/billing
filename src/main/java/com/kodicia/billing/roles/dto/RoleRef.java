package com.kodicia.billing.roles.dto;

import com.kodicia.billing.roles.domain.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** The short form of a role used by the assignment APIs: public id and name. */
@Schema(description = "A role of a user: public id and name.")
public record RoleRef(
		@Schema(description = "Public id of the role.", example = "00000000-0000-4000-8000-00000000a002") UUID publicId,
		@Schema(description = "Name of the role.", example = "SUPPORT") String name) {

	public static RoleRef from(Role role) {
		return new RoleRef(role.publicId(), role.name());
	}
}
