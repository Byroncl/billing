package com.kodicia.billing.transactions.webhook;

/**
 * The closed list of results of one webhook delivery attempt, as recorded in the delivery log. Nothing but this name (and,
 * when the receiver answered, the HTTP status line) says what happened: no URL, header, body or secret is ever attached.
 */
public enum DeliveryOutcome {
	/** The receiver answered 2xx. */
	OK,
	/** The receiver answered with any other status (the status is logged). */
	HTTP_ERROR,
	/** The receiver did not answer within the request budget. */
	TIMEOUT,
	/** The connection failed (DNS, connect, TLS or an unexpected sender failure). */
	CONNECTION_ERROR,
	/** The host resolves to an address the SSRF policy refuses; nothing was sent. */
	BLOCKED_ADDRESS,
	/** The tenant has no (acceptable) webhook URL; nothing was sent. */
	SKIPPED_NO_URL,
	/** The tenant has no webhook secret; nothing was sent (never sent unsigned). */
	SKIPPED_NO_SECRET,
	/** The stored secret could not be decrypted; nothing was sent. */
	SECRET_UNAVAILABLE
}
