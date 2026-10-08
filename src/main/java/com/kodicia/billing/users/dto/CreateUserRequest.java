package com.kodicia.billing.users.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

public record CreateUserRequest(
		@NotBlank @Email @Size(max = 255) String email,
		@NotBlank @Size(min = 8, max = 72) String password,
		@NotBlank @Size(max = 100) String firstName,
		@NotBlank @Size(max = 100) String lastName,
		@Size(max = 30) String phone,
		@Size(max = 500) String profilePhotoUrl,
		@Size(max = 100) @Schema(description = "Public ids of the TENANT roles to give the new user: global roles or custom roles of "
				+ "this tenant. When absent the user gets the role `VIEWER`; an explicit empty list `[]` means no role. An unknown "
				+ "id, a PLATFORM role or a role of another tenant rejects the whole creation with 422 and creates nothing.",
				example = "[\"00000000-0000-4000-8000-00000000b004\"]") List<@NotNull UUID> roleIds) {

	/** BCrypt only uses the first 72 bytes, so multi-byte passwords must fit in 72 bytes. */
	@AssertTrue(message = "password must be at most 72 bytes in UTF-8")
	public boolean isPasswordWithinBcryptLimit() {
		return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
	}

	/** Never print the password. */
	@Override
	public String toString() {
		return "CreateUserRequest[email=" + email + ", firstName=" + firstName + ", lastName=" + lastName + "]";
	}
}
