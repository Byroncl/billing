package com.kodicia.billing.configurations.domain;

import java.time.ZoneId;

/**
 * The platform only operates in Ecuador and only in USD, so these are constants, not columns.
 * A "month" for monthly limits is a calendar month in {@link #ZONE}.
 */
public final class BillingConstants {

	public static final String CURRENCY = "USD";
	public static final ZoneId ZONE = ZoneId.of("America/Guayaquil");

	private BillingConstants() {
	}
}
