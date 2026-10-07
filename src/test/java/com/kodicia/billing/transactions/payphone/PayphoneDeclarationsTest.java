package com.kodicia.billing.transactions.payphone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What Payphone declares to the shared code: reference length, rate limits and its credentials rule. */
class PayphoneDeclarationsTest {

	private static PayphoneGatewayAdapter adapter(PayphoneProperties props) {
		return new PayphoneGatewayAdapter(new PayphoneApi(props), props, Clock.systemUTC());
	}

	@Test
	void theClientReferenceStaysFourteenCharactersOneBelowPayphonesFifteenLimit() {
		assertThat(adapter(new PayphoneProperties(null, 1, null, null)).clientReferenceLength()).isEqualTo(14);
	}

	@Test
	void rateLimitsDefaultToTwentyFivePerMinuteAndThreeSecondsOnDemand() {
		GatewayRateLimits limits = adapter(new PayphoneProperties(null, 1, null, null)).rateLimits();
		assertThat(limits.linksPerMinute()).isEqualTo(25);
		assertThat(limits.statusQueriesPerMinute()).isEqualTo(25);
		assertThat(limits.onDemandCheckInterval()).isEqualTo(Duration.ofSeconds(3));
	}

	@Test
	void rateLimitsComeFromTheProperties() {
		PayphoneProperties props = new PayphoneProperties(null, 1, Duration.ofSeconds(8), null, 10, 12);
		assertThat(adapter(props).rateLimits()).isEqualTo(new GatewayRateLimits(10, 12, Duration.ofSeconds(8)));
		assertThatThrownBy(() -> new PayphoneProperties(null, 1, null, null, -1, 1))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("links-per-minute");
		assertThatThrownBy(() -> new PayphoneProperties(null, 1, null, null, 1, -1))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("status-per-minute");
	}

	@Test
	void theCredentialsRuleIsPayphonesAndKeepsTheOldMessage() {
		PayphoneCredentialsRule rule = new PayphoneCredentialsRule();
		assertThat(rule.gatewayCode()).isEqualTo("PAYPHONE");
		assertThatCode(() -> rule.validate(Map.of("token", "t", "storeId", "s"))).doesNotThrowAnyException();
		assertThatThrownBy(() -> rule.validate(Map.of("token", "SECRET", "storeId", " ")))
				.isInstanceOf(InvalidGatewayCredentialsException.class)
				.hasMessage("The credentials for gateway PAYPHONE must include non-blank text values for 'token' and 'storeId'");
		assertThatThrownBy(() -> rule.validate(null)).isInstanceOf(InvalidGatewayCredentialsException.class);
	}
}
