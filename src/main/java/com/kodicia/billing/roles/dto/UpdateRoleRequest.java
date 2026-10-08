package com.kodicia.billing.roles.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Set;

/** Changes a custom role. Every field is optional but at least one is needed; a present field REPLACES the stored value. */
@Schema(description = "Changes of a custom role. At least one field is required; a present field replaces the stored value.")
public record UpdateRoleRequest(
		@Size(max = 200) @Schema(description = "The new name (same rules as at creation).", example = "Senior auditor",
				nullable = true) String name,
		@Size(max = 2000) @Schema(description = "The new description; a blank text removes it.", example = "Reads everything.",
				nullable = true) String description,
		@Size(max = 200) @Schema(description = "The WHOLE new set of permission codes (a replacement, not a delta); an empty "
				+ "list removes them all.", example = "[\"audit:read\"]", nullable = true) Set<@NotBlank @Size(max = 100) String> permissions) {
}
