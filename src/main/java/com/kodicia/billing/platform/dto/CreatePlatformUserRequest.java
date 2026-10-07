package com.kodicia.billing.platform.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;

public record CreatePlatformUserRequest(
		@NotBlank @Email @Size(max = 255) String email,
		@NotBlank @Size(min = PlatformPasswordPolicy.MIN_LENGTH, max = PlatformPasswordPolicy.MAX_BYTES) String password,
		@NotBlank @Size(max = 100) String firstName,
		@NotBlank @Size(max = 100) String lastName) {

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
