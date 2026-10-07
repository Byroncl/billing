package com.kodicia.billing.platform.domain;

/** A platform user tried to deactivate or block itself; refused (409) so the platform cannot lock itself out. */
public class SelfLockoutException extends RuntimeException {

	public SelfLockoutException() {
		super("A platform user cannot deactivate or block itself.");
	}
}
