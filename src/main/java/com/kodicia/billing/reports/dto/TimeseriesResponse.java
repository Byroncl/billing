package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.Bucket;
import com.kodicia.billing.reports.service.Granularity;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Schema(description = "Day or month buckets (America/Guayaquil) of the period [from, to), without gaps.")
public record TimeseriesResponse(
		@Schema(description = "Bucket size.", allowableValues = { "day", "month" }, example = "day") String granularity,
		@Schema(description = "Start of the period (inclusive).") Instant from,
		@Schema(description = "End of the period (exclusive).") Instant to,
		@Schema(description = "Consecutive buckets; empty ones are included with zeros. The first and last bucket "
				+ "count only the transactions inside the period.") List<BucketResponse> buckets) {

	@Schema(name = "TimeseriesBucket", description = "One day or month.")
	public record BucketResponse(
			@Schema(description = "Local (Guayaquil) date the bucket starts on: the day, or the first of the month.",
					example = "2026-02-28") LocalDate bucketStart,
			@Schema(description = "Transactions created in the bucket, in any status.", example = "5") long count,
			@Schema(description = "Approved transactions in the bucket.", example = "3") long approvedCount,
			@Schema(description = "Sum in USD of the approved transactions, 2 decimals.", example = "75.50") BigDecimal approvedAmount) {
	}

	public static TimeseriesResponse from(Granularity granularity, Instant from, Instant to, List<Bucket> buckets) {
		return new TimeseriesResponse(granularity.wire(), from, to, buckets.stream()
				.map(b -> new BucketResponse(b.bucketStart(), b.count(), b.approvedCount(), b.approvedAmount()))
				.toList());
	}
}
