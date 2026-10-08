package com.kodicia.billing.roles.dto;

import com.kodicia.billing.roles.domain.Permission;
import com.kodicia.billing.roles.domain.PermissionScope;
import io.swagger.v3.oas.annotations.media.Schema;

/** A permission of the catalog (the catalog comes from code; it is read-only in the API). No internal id. */
@Schema(description = "A permission of the catalog. The catalog comes from the application code and cannot be changed "
		+ "through the API.")
public record PermissionResponse(
		@Schema(description = "The code, `resource:action`.", example = "tenants:write") String code,
		@Schema(description = "Who the permission is for: `PLATFORM` (Kodicia staff) or `TENANT` (a tenant's users).",
				example = "PLATFORM") PermissionScope scope,
		@Schema(description = "What the permission allows.", example = "Create and change tenants.") String description,
		@Schema(description = "False when the application no longer declares the code: it grants nothing and cannot be "
				+ "given to a custom role.", example = "true") boolean active) {

	public static PermissionResponse from(Permission permission) {
		return new PermissionResponse(permission.code(), permission.scope(), permission.description(), permission.active());
	}
}
