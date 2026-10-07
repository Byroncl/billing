package com.kodicia.billing.transactions.payphone;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The tenant's Payphone credentials, parsed from the decrypted JSON {@code {"token": "...", "storeId": "..."}}. */
record PayphoneCredentials(String token, String storeId) {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	static PayphoneCredentials parse(String json) {
		try {
			JsonNode node = MAPPER.readTree(json);
			String token = text(node, "token");
			String storeId = text(node, "storeId");
			if (token == null || storeId == null) {
				throw new PayphoneException("Payphone credentials are incomplete");
			}
			return new PayphoneCredentials(token, storeId);
		}
		catch (PayphoneException e) {
			throw e;
		}
		catch (RuntimeException e) {
			throw new PayphoneException("Payphone credentials are unreadable");
		}
	}

	/** JSON for the given values (used by the opt-in live smoke test). */
	public static String toJson(String token, String storeId) {
		return MAPPER.createObjectNode().put("token", token).put("storeId", storeId).toString();
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node == null ? null : node.get(field);
		if (value == null || !value.isString() || value.asString().isBlank()) {
			return null;
		}
		return value.asString().strip();
	}

	@Override
	public String toString() {
		return "PayphoneCredentials[]";
	}
}
