package com.kodicia.billing.tenantportal;

import com.kodicia.billing.roles.service.RoleView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** A TENANT role the caller's users may hold (a global system role or a custom role of the caller's tenant). */
@Schema(name = "PortalRole", description = "A role a user of the caller's tenant may hold, with its permission codes.")
public record PortalRoleResponse(UUID publicId, String name, String description,
		@Schema(description = "True for the roles defined by the application (OWNER, ADMIN, FINANCE, VIEWER).") boolean system,
		List<String> permissions) {

	public static PortalRoleResponse from(RoleView view) {
		var role = view.role();
		return new PortalRoleResponse(role.publicId(), role.name(), role.description(), role.system(), view.permissions());
	}
}
