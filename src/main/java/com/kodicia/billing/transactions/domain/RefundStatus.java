package com.kodicia.billing.transactions.domain;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * The life of a refund: REQUESTED (recorded, its REFUND job is queued) to PROCESSING (a worker took it) to COMPLETED or
 * FAILED (final). A refund can also go from REQUESTED straight to a final status when it cannot even be attempted (for
 * example its window closed while it waited). REQUESTED and PROCESSING are "in flight": they reserve their amount, so
 * concurrent requests can never promise more than the transaction holds. The transaction status is never touched.
 */
public enum RefundStatus {
	REQUESTED, PROCESSING, COMPLETED, FAILED;

	/** Not settled yet: the amount of these refunds is reserved. */
	public static final Set<RefundStatus> IN_FLIGHT = Collections.unmodifiableSet(EnumSet.of(REQUESTED, PROCESSING));

	public boolean isFinal() {
		return !IN_FLIGHT.contains(this);
	}

	public boolean isInFlight() {
		return IN_FLIGHT.contains(this);
	}
}
