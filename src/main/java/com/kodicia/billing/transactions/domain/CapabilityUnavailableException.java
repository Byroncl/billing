package com.kodicia.billing.transactions.domain;

import com.kodicia.billing.gateways.domain.Capability;

/**
 * An optional gateway feature was requested but the gateway's adapter does not support it, or the tenant disabled it.
 * The detail is ONE fixed sentence (answered as 422): it names neither the provider nor the capability, and never
 * carries request data. {@link #capability()} is for logs and tests.
 */
public class CapabilityUnavailableException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public static final String MESSAGE = "The gateway does not support this operation for this tenant.";

	private final Capability capability;

	public CapabilityUnavailableException(Capability capability) {
		super(MESSAGE);
		this.capability = capability;
	}

	public Capability capability() {
		return capability;
	}
}
