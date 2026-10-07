package com.kodicia.billing.login;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Login credentials. The generous size limits only bound the work of a request; policy is checked at creation. */
public record LoginRequest(
		@NotBlank @Size(max = 255) String email,
		@NotBlank @Size(max = 1000) String password) {

	/** Never print the password. */
	@Override
	public String toString() {
		return "LoginRequest[email=" + email + "]";
	}
}
