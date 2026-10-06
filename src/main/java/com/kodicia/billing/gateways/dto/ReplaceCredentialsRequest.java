package com.kodicia.billing.gateways.dto;

import jakarta.validation.constraints.NotEmpty;
import java.util.Map;

public record ReplaceCredentialsRequest(@NotEmpty Map<String, Object> credentials) {

	/** Never print the credentials. */
	@Override
	public String toString() {
		return "ReplaceCredentialsRequest[]";
	}
}
