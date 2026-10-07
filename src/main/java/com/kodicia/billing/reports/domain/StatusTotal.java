package com.kodicia.billing.reports.domain;

import java.math.BigDecimal;

/** Number and USD sum (scale 2) of the transactions in one status. */
public record StatusTotal(long count, BigDecimal amount) {

	public static final StatusTotal ZERO = new StatusTotal(0, new BigDecimal("0.00"));
}
