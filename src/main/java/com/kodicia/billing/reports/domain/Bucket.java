package com.kodicia.billing.reports.domain;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One day (or month) of a timeseries; {@code bucketStart} is the local Guayaquil date the bucket starts on. */
public record Bucket(LocalDate bucketStart, long count, long approvedCount, BigDecimal approvedAmount) {
}
