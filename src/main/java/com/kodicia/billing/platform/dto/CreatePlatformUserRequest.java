package com.kodicia.billing.platform.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

public record CreatePlatformUserRequest(
		@NotBlank @Email @Size(max = 255) String email,
		@NotBlank @Size(min = PlatformPasswordPolicy.MIN_LENGTH, max = PlatformPasswordPolicy.MAX_BYTES) String password,
		@NotBlank @Size(max = 100) String firstName,
		@NotBlank @Size(max = 100) String lastName,
		@Size(max = 100) @Schema(description = "Public ids of the PLATFORM roles to give the new user. When absent the user gets the "
				+ "role `READ_ONLY`; an explicit empty list `[]` means no role (the user can authenticate but call nothing). An "
				+ "unknown id or a role of another scope rejects the whole creation with 422 and creates nothing.",
				example = "[\"00000000-0000-4000-8000-00000000a002\"]") List<@jakarta.validation.constraints.NotNull UUID> roleIds) {

	/** BCrypt only uses the first 72 bytes, so multi-byte passwords must fit in 72 bytes. */
	@AssertTrue(message = "password must be at most 72 bytes in UTF-8")
	public boolean isPasswordWithinBcryptLimit() {
		return password == null || password.getBytes(StandardCharsets.UTF_8).length <= PlatformPasswordPolicy.MAX_BYTES;
	}

	/** Never print the password. */
	@Override
	public String toString() {
		return "CreatePlatformUserRequest[email=" + email + ", firstName=" + firstName + ", lastName=" + lastName + "]";
	}
}
