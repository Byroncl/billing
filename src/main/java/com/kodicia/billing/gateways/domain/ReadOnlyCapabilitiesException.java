package com.kodicia.billing.gateways.domain;

/**
 * A catalog create/patch body tried to set the capability mirror. The adapter code is the source of truth, so the API
 * refuses it with one FIXED detail.
 */
public class ReadOnlyCapabilitiesException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public static final String DETAIL = "capabilities and capabilitiesSyncedAt are read-only: they are declared by "
			+ "the gateway adapter in code and mirrored at startup, so they cannot be set through the API";

	public ReadOnlyCapabilitiesException() {
		super(DETAIL);
	}
}
