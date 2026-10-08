package com.kodicia.billing.roles.dto;

import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.service.RoleView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A role with the permission codes it holds. Roles are identified by their public id; no internal id is exposed. */
@Schema(description = "A role and the permission codes it holds.")
public record RoleResponse(
		@Schema(description = "Public id of the role.", example = "6f1d2a4e-3b7c-4c58-9a21-5d0e8b7a1c33") UUID publicId,
		@Schema(description = "Who can hold the role: `PLATFORM` or `TENANT`.", example = "PLATFORM") PermissionScope scope,
		@Schema(description = "Public id of the tenant that owns the role; null for a global role (every system role and "
				+ "every platform role).", example = "b3a1f6c2-91d4-4e0f-8c55-2a7d9e4b6f10", nullable = true) UUID tenantPublicId,
		@Schema(description = "Name, unique per scope and tenant ignoring case.", example = "Auditor") String name,
		@Schema(description = "Free text, at most 255 characters; null when none.", example = "Reads the audit trail.",
				nullable = true) String description,
		@Schema(description = "True for the roles defined by the application (SUPER_ADMIN, SUPPORT, ...): they can never be "
				+ "changed or deleted through the API.", example = "false") boolean system,
		@Schema(description = "Every permission code the role holds, sorted. A code that is no longer active stays listed "
				+ "on a custom role but grants nothing.", example = "[\"audit:read\", \"ops:read\"]") List<String> permissions,
		@Schema(description = "When the role was created (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant createdAt,
		@Schema(description = "When the role was last changed (ISO-8601, UTC).", example = "2026-02-11T09:30:00Z") Instant updatedAt,
		@Schema(description = "Increases with every change.", example = "0") long version) {

	public static RoleResponse from(RoleView view) {
		var role = view.role();
		return new RoleResponse(role.publicId(), role.scope(), view.tenantPublicId(), role.name(), role.description(),
				role.system(), view.permissions(), role.createdAt(), role.updatedAt(), role.version());
	}
}
