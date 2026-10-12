package com.kodicia.billing.tenantportal;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;

/**
 * Creating a user from the portal: the user always belongs to the caller's tenant and starts with the default role `VIEWER`;
 * roles are given afterwards with `PUT /api/v1/tenant/users/{publicId}/roles` (which needs `roles:write`), so that
 * `users:write` alone can never hand out privileges. Any other property in the body (a tenant, roles) is ignored.
 */
public record CreatePortalUserRequest(
		@NotBlank @Email @Size(max = 255) String email,
		@NotBlank @Size(min = 8, max = 72) String password,
		@NotBlank @Size(max = 100) String firstName,
		@NotBlank @Size(max = 100) String lastName,
		@Size(max = 30) String phone,
		@Size(max = 500) String profilePhotoUrl) {

	/** BCrypt only uses the first 72 bytes, so multi-byte passwords must fit in 72 bytes. */
	@AssertTrue(message = "password must be at most 72 bytes in UTF-8")
	public boolean isPasswordWithinBcryptLimit() {
		return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
	}

	/** Never print the password. */
	@Override
	public String toString() {
		return "CreatePortalUserRequest[email=" + email + "]";
	}
}
