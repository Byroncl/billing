package com.kodicia.billing.transactions.adapter;

/** How a gateway collects the payment. */
public enum GatewayFlow {

	/** The backend charges the gateway itself through a CHARGE job (the original flow). */
	SERVER_CHARGE,

	/**
	 * The gateway hosts the payment page: the backend creates a payment link (after the pay commits), the customer
	 * pays there and a VERIFY job learns the result by querying the gateway.
	 */
	LINK
}
