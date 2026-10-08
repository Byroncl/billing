package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.transactions.service.RefundWindow;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The same-day cutoff of a reversal, computed from the capability document in ITS zone (plain JUnit, no Spring): the deadline is
 * exclusive, so 19:59:59 is inside and 20:00:00 is outside, and the next day is outside whatever the time.
 */
class RefundWindowTest {

	/** 2026-03-10 10:00 in Guayaquil (UTC-5). */
	private static final Instant APPROVED = Instant.parse("2026-03-10T15:00:00Z");

	private static GatewayCapabilities reversal(Map<String, Object> parameters) {
		return GatewayCapabilities.builder().currencies("USD").support(Capability.REVERSAL, parameters).build();
	}

	private static final GatewayCapabilities SAME_DAY_UNTIL_20 = reversal(Map.of("partial", false, "sameDayOnly", true,
			"cutoffLocalTime", "20:00", "zone", "America/Guayaquil"));

	@Test
	void theDeadlineIsTheCutoffOfTheApprovalDayInTheCapabilitysZone() {
		assertThat(RefundWindow.deadline(SAME_DAY_UNTIL_20, APPROVED)).contains(Instant.parse("2026-03-11T01:00:00Z"));
	}

	@Test
	void theDayIsTheLocalDayNotTheUtcDay() {
		// 2026-03-11 01:30 UTC is still 20:30 of March 10 in Guayaquil, and 2026-03-11 06:00 UTC is 01:00 of March 11 there.
		assertThat(RefundWindow.deadline(SAME_DAY_UNTIL_20, Instant.parse("2026-03-11T00:30:00Z")))
				.contains(Instant.parse("2026-03-11T01:00:00Z"));
		assertThat(RefundWindow.deadline(SAME_DAY_UNTIL_20, Instant.parse("2026-03-11T06:00:00Z")))
				.contains(Instant.parse("2026-03-12T01:00:00Z"));
	}

	@Test
	void aPaymentApprovedAfterTheCutoffHasAClosedWindowFromTheStart() {
		Instant approved = Instant.parse("2026-03-11T02:00:00Z"); // 21:00 local
		assertThat(RefundWindow.deadline(SAME_DAY_UNTIL_20, approved)).hasValueSatisfying(d -> assertThat(d).isBefore(approved));
	}

	@Test
	void withoutACutoffTheWindowEndsAtTheEndOfTheLocalDay() {
		GatewayCapabilities caps = reversal(Map.of("sameDayOnly", true, "zone", "America/Guayaquil"));
		assertThat(RefundWindow.deadline(caps, APPROVED)).contains(Instant.parse("2026-03-11T05:00:00Z"));
	}

	@Test
	void withoutAZoneTheDayIsTheUtcDay() {
		GatewayCapabilities caps = reversal(Map.of("sameDayOnly", true));
		assertThat(RefundWindow.deadline(caps, APPROVED)).contains(Instant.parse("2026-03-11T00:00:00Z"));
	}

	@Test
	void aProviderThatIsNotSameDayOnlyHasNoDeadlineWhateverItsOtherParameters() {
		assertThat(RefundWindow.deadline(reversal(Map.of("partial", true, "sameDayOnly", false)), APPROVED)).isEmpty();
		assertThat(RefundWindow.deadline(reversal(Map.of()), APPROVED)).isEmpty();
		assertThat(RefundWindow.deadline(reversal(Map.of("cutoffLocalTime", "20:00", "zone", "America/Guayaquil")), APPROVED))
				.as("a cutoff without sameDayOnly does not limit anything").isEqualTo(Optional.empty());
	}

	@Test
	void aDocumentWithoutReversalHasNoDeadline() {
		GatewayCapabilities none = GatewayCapabilities.builder().currencies("USD").build();
		assertThat(RefundWindow.deadline(none, APPROVED)).isEmpty();
	}
}
