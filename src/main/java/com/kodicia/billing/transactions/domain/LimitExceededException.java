package com.kodicia.billing.transactions.domain;

/** A tenant limit would be exceeded (HTTP 422). The message names the limit. */
public class LimitExceededException extends RuntimeException {

	private final String limit;

	public LimitExceededException(String limit, String message) {
		super(message);
		this.limit = limit;
	}

	public String limit() {
		return limit;
	}
}
