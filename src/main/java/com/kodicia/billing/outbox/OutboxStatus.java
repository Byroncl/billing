package com.kodicia.billing.outbox;

/** Lifecycle of an outbox job: PENDING -> PROCESSING -> DONE | SKIPPED | DEAD (or back to PENDING on retry). */
public enum OutboxStatus {
	PENDING, PROCESSING, DONE, SKIPPED, DEAD
}
