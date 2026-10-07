package com.kodicia.billing.gateways.domain;

/**
 * The closed vocabulary of things a payment gateway may be able to do. Adding a value is a code change reviewed
 * together with the adapter that declares it (and the parameter convention in {@link GatewayCapabilities}); it is
 * never data. The names are stored in the capability documents and in the tenant restrictions, so they must not be
 * renamed.
 */
public enum Capability {

	/** The customer pays on the provider's page, reached through a link the backend creates. */
	LINK_PAYMENT,
	/** The backend charges the customer directly (server to server). */
	DIRECT_CHARGE,
	/** The payment can be looked up at the provider by our reference. */
	STATUS_QUERY,
	/** The provider notifies us of the outcome (a notification endpoint exists for it). */
	EXTERNAL_NOTIFICATION,
	/** The provider exposes a bank catalog the customer can choose from. */
	BANK_CATALOG,
	/** A payment can be reversed at the provider. */
	REVERSAL,
	/** A payment can be refunded in part. */
	PARTIAL_REFUND,
	/** Customer payment methods can be tokenized for later charges. */
	TOKENIZATION,
	/** The customer can pay in installments. */
	INSTALLMENTS
}
