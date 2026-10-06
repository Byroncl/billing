package com.kodicia.billing.tenants.domain;

public class DuplicateSlugException extends RuntimeException {

	public DuplicateSlugException(String slug) {
		super("Tenant slug already in use: " + slug);
	}
}
