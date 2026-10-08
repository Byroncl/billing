package com.kodicia.billing.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * AES-256-GCM over a {@link Keyring}. Do not call it directly: {@code CredentialsCipher} is the single public entry
 * point (and the guard test treats a direct use of this class as an encrypt call site too).
 *
 * <p><b>v2 format</b>: {@code <keyId>.<base64(IV[12] || ciphertext || tag[16])>}, a fresh random 12-byte IV per
 * encryption, and the key id bytes (UTF-8) bound as GCM additional authenticated data, so a stored value cannot be
 * relabelled to another id (even one configured with the same key material) without failing authentication.
 *
 * <p><b>Legacy values</b> (no prefix) were written before rotation without AAD and are read with key {@code k0} and NO
 * AAD, so every value the previous code wrote stays readable.
 */
public final class AesGcmCodec {

	private static final int IV_BYTES = 12;
	private static final int TAG_BITS = 128;
	private static final int MIN_RAW = IV_BYTES + TAG_BITS / 8;
	private static final String DECRYPT_FAILED = "Credentials decryption failed";
	private static final String ENCRYPT_FAILED = "Credentials encryption failed";

	private final Keyring keyring;
	private final SecureRandom random = new SecureRandom();

	public AesGcmCodec(Keyring keyring) {
		this.keyring = keyring;
	}

	/** Encrypts with the active key. */
	public String encrypt(String plaintext) {
		String id = keyring.activeId();
		try {
			byte[] iv = new byte[IV_BYTES];
			random.nextBytes(iv);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, keyring.key(id), new GCMParameterSpec(TAG_BITS, iv));
			cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
			byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
			byte[] payload = ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv).put(encrypted).array();
			return CiphertextFormat.format(id, payload);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(ENCRYPT_FAILED);
		}
	}

	/** Decrypts a legacy or v2 value; see {@code CredentialsCipher#decrypt} for the failures. */
	public String decrypt(String stored) {
		CiphertextFormat.Parsed parsed = CiphertextFormat.parse(stored);
		return switch (parsed.kind()) {
			case LEGACY -> open(CiphertextFormat.LEGACY_KEY_ID, stored, false);
			case V2 -> open(parsed.keyId(), parsed.payload(), true);
			case MALFORMED -> throw new IllegalStateException(DECRYPT_FAILED);
		};
	}

	private String open(String keyId, String base64, boolean bindKeyId) {
		SecretKey key = keyring.key(keyId);
		if (key == null) {
			throw new UnknownKeyIdException(keyId);
		}
		try {
			byte[] raw = Base64.getDecoder().decode(base64);
			if (raw.length < MIN_RAW) {
				throw new IllegalStateException(DECRYPT_FAILED);
			}
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES));
			if (bindKeyId) {
				cipher.updateAAD(keyId.getBytes(StandardCharsets.UTF_8));
			}
			return new String(cipher.doFinal(raw, IV_BYTES, raw.length - IV_BYTES), StandardCharsets.UTF_8);
		}
		catch (GeneralSecurityException | IllegalArgumentException e) {
			throw new IllegalStateException(DECRYPT_FAILED);
		}
	}
}
