package com.kodicia.billing.configurations.dto;

import java.time.Instant;

/** The only place the plain webhook signing secret is ever returned (on generate or rotate). */
public record WebhookSecretResponse(String secret, Instant createdAt) {

	/** Never print the secret. */
	@Override
	public String toString() {
		return "WebhookSecretResponse[createdAt=" + createdAt + "]";
	}
}
