package com.kodicia.billing.transactions.payphone;

import com.kodicia.billing.transactions.adapter.ClientReferences;

/**
 * Payphone's short client reference: 14 random characters of the uppercase base32 alphabet (about 70 bits), one below
 * Payphone's 15-char limit. The generator itself is the generic {@link ClientReferences}; this class only pins
 * Payphone's length, which {@link PayphoneGatewayAdapter#clientReferenceLength()} declares to the shared code.
 */
public final class ClientRefs {

	/** Length of a generated reference; one below Payphone's 15-char limit. */
	public static final int LENGTH = 14;

	private ClientRefs() {
	}

	public static String generate() {
		return ClientReferences.generate(LENGTH);
	}
}
