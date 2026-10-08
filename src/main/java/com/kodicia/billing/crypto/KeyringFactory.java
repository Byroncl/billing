package com.kodicia.billing.crypto;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;

/**
 * Builds and validates the {@link Keyring} from the three properties. Every failure is an
 * {@link InvalidKeyringException} with one of the FIXED messages below: the configured values, ids and key material are
 * never echoed.
 *
 * <ul>
 * <li>{@code gateway.credentials.key} (env {@code GATEWAY_CREDENTIALS_KEY}) defines key {@code k0}. Blank or invalid
 * keeps failing startup exactly as before, EXCEPT that a blank value is accepted when {@code kodicia.crypto.keys} is
 * set (the retirement step: once every row is re-encrypted, k0 may be dropped; a configuration that did not start
 * before still does not start).</li>
 * <li>{@code kodicia.crypto.keys} (env {@code KODICIA_CRYPTO_KEYS}): {@code id:base64,id:base64}. Whitespace around
 * entries, ids and values is trimmed; empty entries, a missing colon, ids that do not match {@code [a-z0-9]{1,8}}
 * (or are {@code legacy}/{@code unknown}, the labels of the status counts), duplicates, {@code k0} and keys that are not
 * base64 of exactly 32 bytes are rejected.</li>
 * <li>{@code kodicia.crypto.active-key-id} (env {@code KODICIA_CRYPTO_ACTIVE_KEY_ID}, blank means {@code k0}) must
 * name a configured key.</li>
 * </ul>
 */
public final class KeyringFactory {

	public static final String LEGACY_KEY_INVALID = "GATEWAY_CREDENTIALS_KEY must be a base64-encoded 32-byte key";
	public static final String KEYS_MALFORMED = "kodicia.crypto.keys must be a comma-separated list of id:base64 entries";
	public static final String KEY_INVALID = "Every key in kodicia.crypto.keys must be a base64-encoded 32-byte key";
	public static final String ID_INVALID = "Key ids must match [a-z0-9]{1,8} and cannot be legacy or unknown";
	public static final String ID_DUPLICATE = "Key ids in kodicia.crypto.keys must be unique";
	public static final String ID_RESERVED = "Key id k0 is reserved for GATEWAY_CREDENTIALS_KEY";
	public static final String ACTIVE_MISSING = "kodicia.crypto.active-key-id must name a configured key";

	private static final int KEY_BYTES = 32;

	private KeyringFactory() {
	}

	public static Keyring create(String legacyBase64Key, String extraKeys, String activeKeyId) {
		String extras = extraKeys == null ? "" : extraKeys.trim();
		String legacy = legacyBase64Key == null ? "" : legacyBase64Key.trim();
		Map<String, SecretKeySpec> keys = new LinkedHashMap<>();
		if (legacy.isEmpty()) {
			if (extras.isEmpty()) {
				throw new InvalidKeyringException(LEGACY_KEY_INVALID);
			}
		}
		else {
			SecretKeySpec key = decode(legacy);
			if (key == null) {
				throw new InvalidKeyringException(LEGACY_KEY_INVALID);
			}
			keys.put(CiphertextFormat.LEGACY_KEY_ID, key);
		}
		if (!extras.isEmpty()) {
			addExtraKeys(extras, keys);
		}
		String active = activeKeyId == null || activeKeyId.isBlank() ? CiphertextFormat.LEGACY_KEY_ID
				: activeKeyId.trim();
		if (!keys.containsKey(active)) {
			throw new InvalidKeyringException(ACTIVE_MISSING);
		}
		return new Keyring(keys, active);
	}

	private static void addExtraKeys(String extras, Map<String, SecretKeySpec> keys) {
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (String raw : extras.split(",", -1)) {
			String entry = raw.trim();
			int colon = entry.indexOf(':');
			if (entry.isEmpty() || colon < 0) {
				throw new InvalidKeyringException(KEYS_MALFORMED);
			}
			String id = entry.substring(0, colon).trim();
			String value = entry.substring(colon + 1).trim();
			if (CiphertextFormat.LEGACY_KEY_ID.equals(id)) {
				throw new InvalidKeyringException(ID_RESERVED);
			}
			if (!CiphertextFormat.isValidKeyId(id) || "legacy".equals(id) || "unknown".equals(id)) {
				throw new InvalidKeyringException(ID_INVALID);
			}
			if (!seen.add(id)) {
				throw new InvalidKeyringException(ID_DUPLICATE);
			}
			SecretKeySpec key = decode(value);
			if (key == null) {
				throw new InvalidKeyringException(KEY_INVALID);
			}
			keys.put(id, key);
		}
	}

	/** The key, or null when the value is not base64 of exactly 32 bytes. */
	private static SecretKeySpec decode(String base64) {
		try {
			byte[] bytes = Base64.getDecoder().decode(base64);
			return bytes.length == KEY_BYTES ? new SecretKeySpec(bytes, "AES") : null;
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}
}
