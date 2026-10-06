package com.kodicia.billing.transactions.webhook;

import java.net.InetAddress;
import java.util.Map;

/**
 * One delivery attempt: the destination (original host, kept for {@code Host} and SNI), the VALIDATED address to
 * connect to (pinning: the sender never resolves again), the headers and the exact body bytes that were signed.
 */
public record WebhookRequest(WebhookTarget target, InetAddress address, Map<String, String> headers, byte[] body) {

	public WebhookRequest {
		headers = Map.copyOf(headers);
	}

	/** Deliberately omits the path, headers (signature) and body. */
	@Override
	public String toString() {
		return "WebhookRequest[host=" + target.host() + ", bodyBytes=" + body.length + "]";
	}
}
