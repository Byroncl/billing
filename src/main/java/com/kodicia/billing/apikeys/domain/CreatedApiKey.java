package com.kodicia.billing.apikeys.domain;

/** A freshly created key plus its one-time plain secret. */
public record CreatedApiKey(ApiKey apiKey, String secret) {

	/** Never print the secret. */
	@Override
	public String toString() {
		return "CreatedApiKey[publicId=" + apiKey.getPublicId() + "]";
	}
}
