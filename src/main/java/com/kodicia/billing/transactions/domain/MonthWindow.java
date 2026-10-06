package com.kodicia.billing.transactions.domain;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Half-open calendar-month window {@code [from, to)} in a zone, expressed as instants. */
public record MonthWindow(Instant from, Instant to) {

	public static MonthWindow containing(Instant instant, ZoneId zone) {
		ZonedDateTime start = instant.atZone(zone).toLocalDate().withDayOfMonth(1).atStartOfDay(zone);
		return new MonthWindow(start.toInstant(), start.plusMonths(1).toInstant());
	}
}
