package com.kodicia.billing.reports.service;

import com.kodicia.billing.shared.InvalidQueryException;
import java.util.Locale;

/** Timeseries bucket size. */
public enum Granularity {

	DAY, MONTH;

	/** Wire form, lower case. */
	public String wire() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** {@code null} means the default ({@link #DAY}); anything but day|month is a 400. */
	public static Granularity parse(String value) {
		if (value == null) {
			return DAY;
		}
		return switch (value.toLowerCase(Locale.ROOT)) {
			case "day" -> DAY;
			case "month" -> MONTH;
			default -> throw new InvalidQueryException("granularity must be 'day' or 'month'");
		};
	}
}
