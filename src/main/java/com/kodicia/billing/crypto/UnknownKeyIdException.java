package com.kodicia.billing.crypto;

/**
 * A stored ciphertext names a key id that is not in the keyring (for example a retired key that still protected some
 * rows). It is an {@link IllegalStateException} like every other undecryptable-secret failure, so each place that
 * already handles an unreadable secret (job RETRY with a fixed reason, link failure, no-credentials outcome) handles it
 * without change. The message is fixed; only the id (not secret) is carried, for the operator-facing status counts.
 */
public final class UnknownKeyIdException extends IllegalStateException {

	public static final String MESSAGE = "Credentials encrypted with an unknown key id";

	private final String keyId;

	public UnknownKeyIdException(String keyId) {
		super(MESSAGE);
		this.keyId = keyId;
	}

	public String keyId() {
		return keyId;
	}
}
