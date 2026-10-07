package com.kodicia.billing.platform.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;

/** Password reset by any platform user: only the new password is needed. */
public record ChangePlatformUserPasswordRequest(
		@NotBlank @Size(min = PlatformPasswordPolicy.MIN_LENGTH, max = PlatformPasswordPolicy.MAX_BYTES) String newPassword) {

	/** BCrypt only uses the first 72 bytes, so multi-byte passwords must fit in 72 bytes. */
	@AssertTrue(message = "password must be at most 72 bytes in UTF-8")
	public boolean isPasswordWithinBcryptLimit() {
		return newPassword == null
				|| newPassword.getBytes(StandardCharsets.UTF_8).length <= PlatformPasswordPolicy.MAX_BYTES;
	}

	/** Never print the password. */
	@Override
	public String toString() {
		return "ChangePlatformUserPasswordRequest[]";
	}
}
