package com.kodicia.billing.roles.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** The WHOLE set of roles a user must hold after the call. */
@Schema(description = "The whole set of roles the user must hold: roles missing from the list are removed, new ones are "
		+ "added, the others are untouched. An empty list removes every role.")
public record ReplaceRolesRequest(
		@NotNull @Size(max = 100) @Schema(description = "Public ids of the roles. Duplicates count once.",
				example = "[\"00000000-0000-4000-8000-00000000a002\"]") List<@NotNull UUID> roleIds) {
}
