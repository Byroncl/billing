package com.kodicia.billing.ops;

/** Unknown outbox job public id (HTTP 404). */
public class OutboxJobNotFoundException extends RuntimeException {

	public OutboxJobNotFoundException() {
		super("Outbox job not found.");
	}
}
