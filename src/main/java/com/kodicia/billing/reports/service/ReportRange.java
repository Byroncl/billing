package com.kodicia.billing.reports.service;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.shared.InvalidQueryException;
import com.kodicia.billing.transactions.domain.MonthWindow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** The reported period {@code [from, to)} (inclusive-exclusive instants). */
public record ReportRange(Instant from, Instant to) {

	public static final Duration MAX = Duration.ofDays(366);

	/**
	 * Each missing bound defaults to the matching bound of the current Guayaquil month.
	 *
	 * @throws InvalidQueryException when {@code from >= to} or the range is longer than 366 days
	 */
	public static ReportRange resolve(Instant from, Instant to, Clock clock) {
		MonthWindow month = MonthWindow.containing(clock.instant(), BillingConstants.ZONE);
		Instant start = from != null ? from : month.from();
		Instant end = to != null ? to : month.to();
		if (!start.isBefore(end)) {
			throw new InvalidQueryException("'from' must be before 'to'");
		}
		if (Duration.between(start, end).compareTo(MAX) > 0) {
			throw new InvalidQueryException("The range must not exceed 366 days");
		}
		return new ReportRange(start, end);
	}
}
