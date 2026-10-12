package com.kodicia.billing.login;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The body of a refresh. The size limit only bounds the work; any content problem is the same 401. */
public record RefreshRequest(@NotNull @Size(max = 4096) String refreshToken) {

	/** Never print the token. */
	@Override
	public String toString() {
		return "RefreshRequest[]";
	}
}
