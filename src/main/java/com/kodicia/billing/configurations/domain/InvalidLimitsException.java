package com.kodicia.billing.configurations.domain;

/** A tenant limits update violates a business rule (mapped to HTTP 400). */
public class InvalidLimitsException extends RuntimeException {

	public InvalidLimitsException(String message) {
		super(message);
	}
}
