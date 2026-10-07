package com.kodicia.billing.transactions.adapter;

import java.time.Instant;

/** A created payment link: where to send the customer, until when it is valid, and the gateway's own id (nullable). */
public record InitiationResult(String url, Instant expiresAt, String gatewayReference) {
}
