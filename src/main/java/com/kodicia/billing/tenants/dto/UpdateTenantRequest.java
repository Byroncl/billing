package com.kodicia.billing.tenants.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Partial update: every field is optional; only non-null fields are applied. */
public record UpdateTenantRequest(
		@Size(max = 150) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String name,
		String description,
		@Size(max = 500) String profilePhotoUrl,
		@Email @Size(max = 255) String email) {
}
