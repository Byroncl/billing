package com.kodicia.billing.users.domain;

public class DuplicateUserEmailException extends RuntimeException {

	public DuplicateUserEmailException(String email) {
		super("User email already in use: " + email);
	}
}
