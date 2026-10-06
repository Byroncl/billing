package com.kodicia.billing.gateways.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM encryption for gateway credentials. Output is base64(IV[12] || ciphertext || tag[16]) with a
 * fresh random IV per call. The key comes from {@code GATEWAY_CREDENTIALS_KEY} (base64, 32 bytes).
 * Plaintext, ciphertext and key are never logged or included in exception messages.
 */
@Component
public class CredentialsCipher {

	private static final int IV_BYTES = 12;
	private static final int TAG_BITS = 128;
	private static final int KEY_BYTES = 32;
	private static final String INVALID_KEY = "GATEWAY_CREDENTIALS_KEY must be a base64-encoded 32-byte key";

	private final SecretKeySpec key;
	private final SecureRandom random = new SecureRandom();

	public CredentialsCipher(@Value("${gateway.credentials.key:}") String base64Key) {
		if (base64Key == null || base64Key.isBlank()) {
			throw new IllegalStateException(INVALID_KEY);
		}
		byte[] bytes;
		try {
			bytes = Base64.getDecoder().decode(base64Key.trim());
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException(INVALID_KEY);
		}
		if (bytes.length != KEY_BYTES) {
			throw new IllegalStateException(INVALID_KEY);
		}
		this.key = new SecretKeySpec(bytes, "AES");
	}

	public String encrypt(String plaintext) {
		try {
			byte[] iv = new byte[IV_BYTES];
			random.nextBytes(iv);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
			byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
			return Base64.getEncoder().encodeToString(ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv)
					.put(encrypted).array());
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("Credentials encryption failed");
		}
	}

	public String decrypt(String encoded) {
		try {
			byte[] raw = Base64.getDecoder().decode(encoded);
			if (raw.length < IV_BYTES + TAG_BITS / 8) {
				throw new IllegalStateException("Credentials decryption failed");
			}
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES));
			return new String(cipher.doFinal(raw, IV_BYTES, raw.length - IV_BYTES), StandardCharsets.UTF_8);
		}
		catch (GeneralSecurityException | IllegalArgumentException e) {
			throw new IllegalStateException("Credentials decryption failed");
		}
	}

	@Override
	public String toString() {
		return "CredentialsCipher[AES-256-GCM]";
	}
}
