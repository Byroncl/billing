package com.kodicia.billing.reports.domain;

import java.math.BigDecimal;

/**
 * Transaction figures of a period (all amounts USD, scale 2). {@code pending} sums every in-flight status (PENDING, QUEUED,
 * AWAITING_PAYMENT); {@code canceled} and {@code expired} are their own buckets. {@code approvalRate} is approved / (approved +
 * declined + failed) by count, as a fraction with 4 decimals, {@code null} when that denominator is 0 (canceled and
 * expired payments are customer behavior and never enter the rate);
 * {@code averageApprovedTicket} is {@code null} when nothing was approved.
 */
public record Summary(StatusTotal pending, StatusTotal approved, StatusTotal declined, StatusTotal failed,
		StatusTotal canceled, StatusTotal expired, long totalCount, BigDecimal approvedAmount, BigDecimal approvalRate, BigDecimal averageApprovedTicket) {
}
