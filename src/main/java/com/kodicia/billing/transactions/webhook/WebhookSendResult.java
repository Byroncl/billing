package com.kodicia.billing.transactions.webhook;

/** What happened to one attempt. Carries no exception text and no response content. */
public record WebhookSendResult(Kind kind, int status) {

	public enum Kind {
		RESPONSE, TIMEOUT, CONNECTION_ERROR
	}

	public static WebhookSendResult response(int status) {
		return new WebhookSendResult(Kind.RESPONSE, status);
	}

	public static WebhookSendResult timeout() {
		return new WebhookSendResult(Kind.TIMEOUT, 0);
	}

	public static WebhookSendResult connectionError() {
		return new WebhookSendResult(Kind.CONNECTION_ERROR, 0);
	}
}
