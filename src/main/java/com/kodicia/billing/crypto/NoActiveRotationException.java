package com.kodicia.billing.crypto;

/** Cancel was asked but no run is active (answered 409). */
public class NoActiveRotationException extends RuntimeException {

	public static final String MESSAGE = "There is no active re-encryption run to cancel.";

	public NoActiveRotationException() {
		super(MESSAGE);
	}
}
