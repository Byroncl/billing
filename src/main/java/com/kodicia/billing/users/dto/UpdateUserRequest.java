package com.kodicia.billing.users.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Partial update: every field is optional; only non-null fields are applied. */
public record UpdateUserRequest(
		@Size(max = 100) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String firstName,
		@Size(max = 100) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String lastName,
		@Size(max = 30) String phone,
		@Size(max = 500) String profilePhotoUrl,
		@Email @Size(max = 255) String email) {
}
