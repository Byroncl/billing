package com.kodicia.billing.crypto;

import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The stored ciphertext format and its detection, without any cryptography.
 *
 * <ul>
 * <li><b>v2</b>: {@code <keyId>.<base64(IV[12] || ciphertext || tag[16])>} where {@code keyId} matches
 * {@code [a-z0-9]{1,8}} (so the prefix adds at most 9 characters) and the payload is standard base64.</li>
 * <li><b>legacy</b>: plain base64 of the same bytes, written before key rotation existed; it has no key id and is read
 * with the fixed legacy key {@code k0}.</li>
 * </ul>
 *
 * Detection is unambiguous because standard base64 never contains a dot: a value with no dot is legacy; a value whose
 * first dot sits at index 1..8 after {@code [a-z0-9]} characters and is followed by a base64 payload is v2; ANY other
 * dotted value is malformed (never legacy, never a known key), so it can neither be mistaken for a key id nor decrypt.
 */
public final class CiphertextFormat {

	/** The id of the key {@code GATEWAY_CREDENTIALS_KEY} defines, and the key legacy values are read with. */
	public static final String LEGACY_KEY_ID = "k0";
	/** At most {@code 8} id characters plus the dot. */
	public static final int MAX_PREFIX_LENGTH = 9;

	private static final Pattern KEY_ID = Pattern.compile("[a-z0-9]{1,8}");
	private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]+={0,2}");

	/** How a stored value is classified. */
	public enum Kind {
		LEGACY, V2, MALFORMED
	}

	/** The classification; {@code keyId} and {@code payload} are set only for {@link Kind#V2}. */
	public record Parsed(Kind kind, String keyId, String payload) {

		/** Never prints the payload. */
		@Override
		public String toString() {
			return "Parsed[kind=" + kind + ", keyId=" + keyId + "]";
		}
	}

	private CiphertextFormat() {
	}

	public static boolean isValidKeyId(String id) {
		return id != null && KEY_ID.matcher(id).matches();
	}

	/** {@code keyId + "." + base64(payload)}. */
	public static String format(String keyId, byte[] payload) {
		return keyId + "." + Base64.getEncoder().encodeToString(payload);
	}

	public static Parsed parse(String value) {
		int dot = value.indexOf('.');
		if (dot < 0) {
			return new Parsed(Kind.LEGACY, null, null);
		}
		if (dot < 1 || dot > MAX_PREFIX_LENGTH - 1) {
			return new Parsed(Kind.MALFORMED, null, null);
		}
		String id = value.substring(0, dot);
		String payload = value.substring(dot + 1);
		if (!isValidKeyId(id) || !BASE64.matcher(payload).matches()) {
			return new Parsed(Kind.MALFORMED, null, null);
		}
		return new Parsed(Kind.V2, id, payload);
	}

	/** The key id a v2 value names, without decrypting; empty for legacy and malformed values. */
	public static Optional<String> keyIdOf(String value) {
		Parsed parsed = parse(value);
		return parsed.kind() == Kind.V2 ? Optional.of(parsed.keyId()) : Optional.empty();
	}

	/** True when the value is v2 and names exactly {@code keyId} (legacy values are under no key id). */
	public static boolean isUnderKey(String value, String keyId) {
		return keyIdOf(value).filter(keyId::equals).isPresent();
	}
}
