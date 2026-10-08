package com.kodicia.billing.ops;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The state of the whole outbox: counts by job type and status, the age of the oldest due job per type, the dead count. */
@Schema(description = "Outbox summary: jobs per type and status, the age of the oldest due PENDING job per type and the total "
		+ "of DEAD jobs.")
public record OutboxSummaryResponse(
		@Schema(description = "When the summary was computed (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant generatedAt,
		@Schema(description = "Jobs that are DEAD across all types: the ones that need a decision (retry or cancel).", example = "3") long deadCount,
		@Schema(description = "One entry per job type (the four known types always appear, with zeros).") List<TypeSummary> types) {

	@Schema(description = "Jobs of one type.")
	public record TypeSummary(
			@Schema(description = "Job type: CHARGE, VERIFY, INITIATE_LINK or WEBHOOK.", example = "WEBHOOK") String type,
			@Schema(description = "Number of jobs per status: PENDING, PROCESSING, DONE, SKIPPED, DEAD (all five always present).",
					example = "{\"PENDING\":2,\"PROCESSING\":0,\"DONE\":120,\"SKIPPED\":4,\"DEAD\":1}") Map<String, Long> counts,
			@Schema(description = "Seconds since the earliest next attempt of the PENDING jobs that are already due (how late the "
					+ "oldest waiting job is). Null when no PENDING job of the type is due.", example = "1800", nullable = true) Long oldestDueAgeSeconds) {
	}

	public static OutboxSummaryResponse from(OutboxOpsService.Summary s) {
		List<TypeSummary> types = s.types().stream().map(t -> {
			Map<String, Long> counts = new LinkedHashMap<>();
			t.counts().forEach((status, n) -> counts.put(status.name(), n));
			return new TypeSummary(t.type(), counts, t.oldestDueAgeSeconds());
		}).toList();
		return new OutboxSummaryResponse(s.generatedAt(), s.deadCount(), types);
	}
}
