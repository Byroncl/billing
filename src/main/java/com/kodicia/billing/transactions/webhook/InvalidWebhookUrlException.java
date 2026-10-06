package com.kodicia.billing.transactions.webhook;

/** A stored webhook URL is not acceptable. The message is fixed: it never echoes the URL (it may hold tokens). */
public class InvalidWebhookUrlException extends IllegalArgumentException {

	public InvalidWebhookUrlException() {
		super("Invalid webhook URL");
	}
}
