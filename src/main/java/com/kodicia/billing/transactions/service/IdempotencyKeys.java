package com.kodicia.billing.transactions.service;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.transactions.domain.InvalidIdempotencyKeyException;
import com.kodicia.billing.transactions.dto.CreateCheckoutSessionRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Header validation and the canonical request hash behind {@code Idempotency-Key}. */
public final class IdempotencyKeys {

	public static final String HEADER = "Idempotency-Key";
	public static final String REPLAYED_HEADER = "Idempotent-Replayed";
	public static final int MAX_LENGTH = 128;

	private static final Pattern VALID = Pattern.compile("[A-Za-z0-9_-]{1,128}");

	private IdempotencyKeys() {
	}

	/** @throws InvalidIdempotencyKeyException unless the value is 1..128 characters of {@code [A-Za-z0-9_-]} */
	public static String validate(String key) {
		if (key == null || !VALID.matcher(key).matches()) {
			throw new InvalidIdempotencyKeyException(
					HEADER + " must be 1 to " + MAX_LENGTH + " characters of letters, digits, '_' or '-'");
		}
		return key;
	}

	/**
	 * SHA-256 (hex) of a canonical form of the request. The canonical form is built from the parsed values, so JSON
	 * key order, whitespace and unknown properties never matter, while every value does: external id, description,
	 * gateway code, the amount (compared at the 2-decimal scale the session is stored with, so {@code 10} equals
	 * {@code 10.00}), the effective lifetime (absent equals the default) and the metadata tree (map keys sorted, array
	 * order and JSON number types kept). Strings are length-prefixed, so no value can imitate a separator.
	 */
	public static String requestHash(CreateCheckoutSessionRequest r) {
		StringBuilder sb = new StringBuilder("v1|");
		string(sb, r.externalId());
		sb.append('|');
		sb.append(r.amount() == null ? "z" : "n" + r.amount().setScale(2, RoundingMode.HALF_UP).toPlainString());
		sb.append('|');
		string(sb, r.description());
		sb.append('|');
		string(sb, r.gatewayCode());
		sb.append('|').append(r.effectiveExpiresInSeconds()).append('|');
		value(sb, r.metadata());
		return ApiKeySecrets.hash(sb.toString());
	}

	private static void string(StringBuilder sb, String s) {
		if (s == null) {
			sb.append('z');
		}
		else {
			sb.append('s').append(s.length()).append(':').append(s);
		}
	}

	private static void value(StringBuilder sb, Object v) {
		if (v == null) {
			sb.append('z');
		}
		else if (v instanceof String s) {
			string(sb, s);
		}
		else if (v instanceof Boolean b) {
			sb.append(b ? "b1" : "b0");
		}
		else if (v instanceof BigDecimal d) {
			sb.append('n').append(d.toPlainString());
		}
		else if (v instanceof Number n) {
			sb.append('n').append(n);
		}
		else if (v instanceof Map<?, ?> m) {
			TreeMap<String, Object> sorted = new TreeMap<>();
			m.forEach((k, val) -> sorted.put(String.valueOf(k), val));
			sb.append('{');
			sorted.forEach((k, val) -> {
				string(sb, k);
				sb.append('=');
				value(sb, val);
				sb.append(',');
			});
			sb.append('}');
		}
		else if (v instanceof Collection<?> c) {
			List<Object> items = new ArrayList<>(c);
			sb.append('[');
			items.forEach(item -> {
				value(sb, item);
				sb.append(',');
			});
			sb.append(']');
		}
		else {
			string(sb, String.valueOf(v));
		}
	}
}
