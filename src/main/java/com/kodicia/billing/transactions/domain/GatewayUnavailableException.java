package com.kodicia.billing.transactions.domain;

/** The gateway does not exist, is inactive in the catalog or is not enabled for the tenant (HTTP 409). */
public class GatewayUnavailableException extends RuntimeException {

	public GatewayUnavailableException(String message) {
		super(message);
	}
}
