package com.kodicia.billing.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.reports.service.DayOffset;
import com.kodicia.billing.reports.service.Granularity;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.shared.InvalidQueryException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ReportRangeTest {

	// 2026-02-15 07:00 in Guayaquil.
	static final Clock CLOCK = Clock.fixed(Instant.parse("2026-02-15T12:00:00Z"), ZoneOffset.UTC);
	static final Instant FEB_FROM = Instant.parse("2026-02-01T05:00:00Z");
	static final Instant FEB_TO = Instant.parse("2026-03-01T05:00:00Z");

	@Test
	void defaultsToTheCurrentGuayaquilMonth() {
		ReportRange r = ReportRange.resolve(null, null, CLOCK);
		assertThat(r.from()).isEqualTo(FEB_FROM);
		assertThat(r.to()).isEqualTo(FEB_TO);
	}

	@Test
	void defaultMonthFollowsLocalTimeNotUtc() {
		// 2026-03-01T03:30Z is still Feb 28 locally, so the current month is February.
		Clock lateFeb = Clock.fixed(Instant.parse("2026-03-01T03:30:00Z"), ZoneOffset.UTC);
		ReportRange r = ReportRange.resolve(null, null, lateFeb);
		assertThat(r.from()).isEqualTo(FEB_FROM);
		assertThat(r.to()).isEqualTo(FEB_TO);
	}

	@Test
	void eachMissingBoundDefaultsIndependently() {
		Instant from = Instant.parse("2026-02-10T00:00:00Z");
		ReportRange onlyFrom = ReportRange.resolve(from, null, CLOCK);
		assertThat(onlyFrom.from()).isEqualTo(from);
		assertThat(onlyFrom.to()).isEqualTo(FEB_TO);
		Instant to = Instant.parse("2026-02-20T00:00:00Z");
		ReportRange onlyTo = ReportRange.resolve(null, to, CLOCK);
		assertThat(onlyTo.from()).isEqualTo(FEB_FROM);
		assertThat(onlyTo.to()).isEqualTo(to);
	}

	@Test
	void fromMustBeBeforeTo() {
		Instant t = Instant.parse("2026-02-10T00:00:00Z");
		assertThatThrownBy(() -> ReportRange.resolve(t, t, CLOCK)).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> ReportRange.resolve(t.plusSeconds(1), t, CLOCK))
				.isInstanceOf(InvalidQueryException.class);
	}

	@Test
	void maxRangeIs366Days() {
		Instant from = Instant.parse("2026-01-01T05:00:00Z");
		assertThat(ReportRange.resolve(from, from.plus(Duration.ofDays(366)), CLOCK).to())
				.isEqualTo(from.plus(Duration.ofDays(366)));
		assertThatThrownBy(() -> ReportRange.resolve(from, from.plus(Duration.ofDays(366)).plusSeconds(1), CLOCK))
				.isInstanceOf(InvalidQueryException.class).hasMessageContaining("366");
	}

	@Test
	void granularityParsesDayAndMonthCaseInsensitively() {
		assertThat(Granularity.parse(null)).isEqualTo(Granularity.DAY);
		assertThat(Granularity.parse("day")).isEqualTo(Granularity.DAY);
		assertThat(Granularity.parse("MONTH")).isEqualTo(Granularity.MONTH);
		assertThatThrownBy(() -> Granularity.parse("week")).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> Granularity.parse("")).isInstanceOf(InvalidQueryException.class);
	}

	@Test
	void guayaquilHasAConstantMinusFiveOffset() {
		ZoneId guayaquil = ZoneId.of("America/Guayaquil");
		assertThat(DayOffset.seconds(guayaquil, FEB_FROM, FEB_TO)).isEqualTo(-5L * 3600);
	}

	@Test
	void aZoneWhoseOffsetChangesInsideTheRangeIsRejected() {
		ZoneId newYork = ZoneId.of("America/New_York");
		assertThatThrownBy(() -> DayOffset.seconds(newYork, Instant.parse("2026-03-01T00:00:00Z"),
				Instant.parse("2026-04-01T00:00:00Z"))).isInstanceOf(IllegalStateException.class);
	}
}
