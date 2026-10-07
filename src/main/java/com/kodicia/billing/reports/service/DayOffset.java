package com.kodicia.billing.reports.service;

import java.time.Instant;
import java.time.ZoneId;

/**
 * The constant UTC offset a zone has over a range, used to bucket by local day with plain integer arithmetic in
 * SQL. America/Guayaquil has no DST (UTC-5 since 1993); a zone whose offset changes inside the range is refused
 * rather than silently mis-bucketed.
 */
public final class DayOffset {

	private DayOffset() {
	}

	/** @throws IllegalStateException when the offset is not constant over {@code [from, to)} */
	public static long seconds(ZoneId zone, Instant from, Instant to) {
		var rules = zone.getRules();
		int offset = rules.getOffset(from).getTotalSeconds();
		var next = rules.nextTransition(from);
		if (next != null && next.getInstant().isBefore(to)) {
			throw new IllegalStateException("Zone " + zone + " changes its UTC offset inside the requested range");
		}
		return offset;
	}
}
