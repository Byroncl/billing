package com.kodicia.billing.tenants.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateTenantRequest(
		@NotBlank @Size(max = 150) String name,
		@NotBlank @Size(max = 100) @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$", message = "must be lowercase letters, digits and hyphens") String slug,
		String description,
		@Size(max = 500) String profilePhotoUrl,
		@NotBlank @Email @Size(max = 255) String email) {
}
