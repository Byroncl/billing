package com.kodicia.billing.transactions.webhook;

/**
 * Port that performs one HTTPS POST to a VALIDATED address. Implementations must not follow redirects, must not
 * resolve names, and must never throw or log request content: failures are returned as results.
 */
public interface WebhookSender {

	WebhookSendResult send(WebhookRequest request);
}
