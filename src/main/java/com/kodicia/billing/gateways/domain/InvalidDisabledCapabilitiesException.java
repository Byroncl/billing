package com.kodicia.billing.gateways.domain;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * The {@code disabledCapabilities} of a tenant gateway are not acceptable. The detail is always one of three FIXED
 * sentences: it never echoes what the caller sent.
 */
public class InvalidDisabledCapabilitiesException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private InvalidDisabledCapabilitiesException(String message) {
		super(message);
	}

	/** A name that is not in the vocabulary. */
	public static InvalidDisabledCapabilitiesException unknown() {
		return new InvalidDisabledCapabilitiesException(
				"disabledCapabilities must only contain known capability names: "
						+ Arrays.stream(Capability.values()).map(Capability::name).collect(Collectors.joining(", ")));
	}

	/** A known capability the gateway's adapter does not support. */
	public static InvalidDisabledCapabilitiesException unsupported() {
		return new InvalidDisabledCapabilitiesException(
				"disabledCapabilities can only disable capabilities the gateway supports");
	}

	/** The gateway has no adapter, so it declares nothing that could be disabled. */
	public static InvalidDisabledCapabilitiesException noDeclaration() {
		return new InvalidDisabledCapabilitiesException(
				"This gateway has no capability declaration, so no capability can be disabled");
	}
}
