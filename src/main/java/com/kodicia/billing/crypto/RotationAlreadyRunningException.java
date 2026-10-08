package com.kodicia.billing.crypto;

/** A re-encryption run is already active: only one may run at a time (answered 409). */
public class RotationAlreadyRunningException extends RuntimeException {

	public static final String MESSAGE = "A re-encryption run is already active. Wait for it to finish or cancel it first.";

	public RotationAlreadyRunningException() {
		super(MESSAGE);
	}
}
