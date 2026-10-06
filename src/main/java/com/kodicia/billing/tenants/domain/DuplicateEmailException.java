package com.kodicia.billing.tenants.domain;

public class DuplicateEmailException extends RuntimeException {

	public DuplicateEmailException(String email) {
		super("Tenant email already in use: " + email);
	}
}
