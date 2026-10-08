package com.kodicia.billing.apikeys.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;

/** Catalog of scopes an API key can carry (one per group of endpoints). Extendable. */
public enum ApiKeyScope {

	USERS_READ("users:read"),
	USERS_WRITE("users:write"),
	GATEWAYS_READ("gateways:read"),
	GATEWAYS_WRITE("gateways:write"),
	TRANSACTIONS_CREATE("transactions:create"),
	TRANSACTIONS_READ("transactions:read"),
	CONFIGURATIONS_READ("configurations:read"),
	CONFIGURATIONS_WRITE("configurations:write"),
	/** Ask for the webhook of one of the tenant's final transactions to be delivered again (T38b). Never granted to older keys. */
	WEBHOOKS_WRITE("webhooks:write"),
	/** Ask for a refund of one of the tenant's approved transactions (T35a). Never granted to older keys. */
	REFUNDS_WRITE("refunds:write"),
	/** Read the tenant's refunds (T35a). Never granted to older keys. */
	REFUNDS_READ("refunds:read");

	private final String value;

	ApiKeyScope(String value) {
		this.value = value;
	}

	/** Wire representation, e.g. {@code transactions:create}. */
	@JsonValue
	public String value() {
		return value;
	}

	/** @throws IllegalArgumentException when the value is not in the catalog */
	@JsonCreator
	public static ApiKeyScope fromValue(String value) {
		return Arrays.stream(values()).filter(s -> s.value.equals(value)).findFirst()
				.orElseThrow(() -> new IllegalArgumentException("Unknown scope: " + value));
	}
}
