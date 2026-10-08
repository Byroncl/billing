package com.kodicia.billing.gateways.service;

import com.kodicia.billing.crypto.AesGcmCodec;
import com.kodicia.billing.crypto.CiphertextFormat;
import com.kodicia.billing.crypto.Keyring;
import com.kodicia.billing.crypto.KeyringFactory;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * THE single place for encrypting and decrypting stored secrets (tenant gateway credentials, webhook secrets, idempotency
 * replay tokens). AES-256-GCM with a fresh random IV per call. New writes use the ACTIVE key of the keyring and the
 * v2 format {@code <keyId>.<base64(IV[12] || ciphertext || tag[16])}; values without a key prefix are LEGACY (written
 * before key rotation existed) and decrypt with key {@code k0}, which is {@code GATEWAY_CREDENTIALS_KEY}. The keyring
 * comes from {@code gateway.credentials.key} (k0), {@code kodicia.crypto.keys} (more keys) and
 * {@code kodicia.crypto.active-key-id}. See {@link com.kodicia.billing.crypto.AesGcmCodec} for the byte-level format.
 * Plaintext, ciphertext and keys are never logged or included in exception messages.
 *
 * <p>Every production class that calls {@link #encrypt} must be a declared writer of a registered
 * {@link com.kodicia.billing.crypto.EncryptedColumn}: {@code EncryptedWritersGuardTest} enforces it.
 */
@Component
public class CredentialsCipher {

	private final Keyring keyring;
	private final AesGcmCodec codec;

	@Autowired
	public CredentialsCipher(@Value("${gateway.credentials.key:}") String legacyBase64Key,
			@Value("${kodicia.crypto.keys:}") String extraKeys,
			@Value("${kodicia.crypto.active-key-id:k0}") String activeKeyId) {
		this(KeyringFactory.create(legacyBase64Key, extraKeys, activeKeyId));
	}

	/** Today's single-key deployment: only {@code GATEWAY_CREDENTIALS_KEY}. */
	public CredentialsCipher(String legacyBase64Key) {
		this(KeyringFactory.create(legacyBase64Key, "", "k0"));
	}

	public CredentialsCipher(Keyring keyring) {
		this.keyring = keyring;
		this.codec = new AesGcmCodec(keyring);
	}

	/** Encrypts with the active key; the result is {@code <activeKeyId>.<base64>}. */
	public String encrypt(String plaintext) {
		return codec.encrypt(plaintext);
	}

	/**
	 * Decrypts a legacy or v2 value with the key it names. An id that is not in the keyring throws
	 * {@link com.kodicia.billing.crypto.UnknownKeyIdException}; anything else that cannot be read throws
	 * {@code IllegalStateException("Credentials decryption failed")}, exactly as before key rotation.
	 */
	public String decrypt(String encoded) {
		return codec.decrypt(encoded);
	}

	/** The key id new writes use. */
	public String activeKeyId() {
		return keyring.activeId();
	}

	/** The configured key ids (never key material). */
	public List<String> keyIds() {
		return keyring.ids();
	}

	/** The key id a stored value names, without decrypting it; empty for legacy and malformed values. */
	public Optional<String> keyIdOf(String stored) {
		return CiphertextFormat.keyIdOf(stored);
	}

	/** True when the value is already v2 under the active key (nothing to re-encrypt). */
	public boolean isUnderActiveKey(String stored) {
		return CiphertextFormat.isUnderKey(stored, keyring.activeId());
	}

	@Override
	public String toString() {
		return "CredentialsCipher[AES-256-GCM]";
	}
}
