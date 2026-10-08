package com.kodicia.billing.roles.dto;

import com.kodicia.billing.roles.domain.PermissionScope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Set;
import java.util.UUID;

/**
 * Creates a CUSTOM role. The generous size limits only bound the input; the real rules (name 1 to 64 characters, no
 * control characters, description at most 255, permissions of the scope of the role) are the role rules and answer 422.
 */
@Schema(description = "A custom role to create.")
public record CreateRoleRequest(
		@NotNull @Schema(description = "`PLATFORM` (global, for Kodicia staff) or `TENANT` (for a tenant's users).",
				example = "PLATFORM") PermissionScope scope,
		@Schema(description = "Only with scope `TENANT`: public id of the tenant that owns the role. Omit it for a global "
				+ "tenant role (any tenant's user may hold it). Never allowed with scope `PLATFORM`.",
				example = "b3a1f6c2-91d4-4e0f-8c55-2a7d9e4b6f10", nullable = true) UUID tenantPublicId,
		@NotNull @Size(max = 200) @Schema(description = "1 to 64 characters, unique per scope and tenant ignoring case "
				+ "(a tenant-owned role also cannot reuse the name of a global role of its scope).", example = "Auditor") String name,
		@Size(max = 2000) @Schema(description = "At most 255 characters; blank means none.", example = "Reads the audit trail.",
				nullable = true) String description,
		@NotNull @Size(max = 200) @Schema(description = "The permission codes to give, all active and all of the scope of the "
				+ "role. May be empty.", example = "[\"audit:read\", \"ops:read\"]") Set<@NotBlank @Size(max = 100) String> permissions) {
}
