package com.kodicia.billing.crypto;

/**
 * The configured keyring is invalid. The message is one of a few FIXED texts and never echoes a configured value or
 * key material, so a misconfiguration can be diagnosed without leaking anything into logs.
 */
public class InvalidKeyringException extends IllegalStateException {

	public InvalidKeyringException(String fixedMessage) {
		super(fixedMessage);
	}
}
