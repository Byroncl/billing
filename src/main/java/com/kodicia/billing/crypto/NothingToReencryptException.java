package com.kodicia.billing.crypto;

/** Every stored secret is already under the active key: there is nothing to re-encrypt (answered 422). */
public class NothingToReencryptException extends RuntimeException {

	public static final String MESSAGE = "Nothing to re-encrypt: every stored secret is already under the active key.";

	public NothingToReencryptException() {
		super(MESSAGE);
	}
}
