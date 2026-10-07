package com.kodicia.billing.platform.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Partial update of the names; every field is optional. Email and password have their own flows. */
public record UpdatePlatformUserRequest(
		@Size(max = 100) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String firstName,
		@Size(max = 100) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String lastName) {
}
