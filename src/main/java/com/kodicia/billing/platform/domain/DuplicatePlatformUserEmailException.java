package com.kodicia.billing.platform.domain;

public class DuplicatePlatformUserEmailException extends RuntimeException {

	public DuplicatePlatformUserEmailException(String email) {
		super("Platform user email already in use: " + email);
	}
}
