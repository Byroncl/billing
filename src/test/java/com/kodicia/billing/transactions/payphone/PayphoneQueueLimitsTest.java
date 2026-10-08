package com.kodicia.billing.transactions.payphone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The queue limits flow from the adapter: the budgets and the maximum queue wait are the provider's declaration. */
class PayphoneQueueLimitsTest {

	private static PayphoneGatewayAdapter adapter(PayphoneProperties props) {
		return new PayphoneGatewayAdapter(new PayphoneApi(props), props, Clock.systemUTC());
	}

	@Test
	void theLimitsRecordKeepsItsThreeArgumentFormWithTheDocumentedDefaultWait() {
		assertThat(GatewayRateLimits.DEFAULT_MAX_QUEUE_WAIT).isEqualTo(Duration.ofSeconds(120));
		GatewayRateLimits limits = new GatewayRateLimits(7, 9, Duration.ofSeconds(30));
		assertThat(limits.maxQueueWait()).isEqualTo(Duration.ofSeconds(120));
		assertThat(GatewayRateLimits.UNLIMITED.maxQueueWait()).isEqualTo(Duration.ofSeconds(120));
		assertThat(new GatewayRateLimits(7, 9, Duration.ofSeconds(30), null).maxQueueWait())
				.isEqualTo(Duration.ofSeconds(120));
		assertThat(new GatewayRateLimits(7, 9, Duration.ofSeconds(30), Duration.ofSeconds(45)).maxQueueWait())
				.isEqualTo(Duration.ofSeconds(45));
		assertThat(new GatewayRateLimits(7, 9, null).equals(new GatewayRateLimits(7, 9, Duration.ofSeconds(3))))
				.isTrue();
	}

	@Test
	void aNegativeMaximumWaitIsRejected() {
		assertThatThrownBy(() -> new GatewayRateLimits(7, 9, null, Duration.ofSeconds(-1)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void payphoneDeclaresTheConfiguredMaximumWaitWithAHundredAndTwentySecondsDefault() {
		assertThat(new PayphoneProperties(null, 1, null, null).maxQueueWait()).isEqualTo(Duration.ofSeconds(120));
		assertThat(adapter(new PayphoneProperties(null, 1, null, null)).rateLimits().maxQueueWait())
				.isEqualTo(Duration.ofSeconds(120));
		PayphoneProperties props = new PayphoneProperties(null, 1, Duration.ofSeconds(8), null, 10, 12,
				Duration.ofSeconds(45));
		GatewayRateLimits limits = adapter(props).rateLimits();
		assertThat(limits.maxQueueWait()).isEqualTo(Duration.ofSeconds(45));
		assertThat(limits.linksPerMinute()).isEqualTo(10);
		assertThat(limits.statusQueriesPerMinute()).isEqualTo(12);
		assertThat(limits.onDemandCheckInterval()).isEqualTo(Duration.ofSeconds(8));
		assertThatThrownBy(() -> new PayphoneProperties(null, 1, null, null, 10, 12, Duration.ofSeconds(-1)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theCapabilityDocumentDoesNotCarryTheQueuePolicy() {
		PayphoneProperties props = new PayphoneProperties(null, 1, null, null, 25, 25, Duration.ofSeconds(45));
		String document = adapter(props).capabilities().toString();
		assertThat(document).doesNotContain("maxQueueWait");
		assertThat(adapter(props).capabilities())
				.isEqualTo(adapter(new PayphoneProperties(null, 1, null, null, 25, 25)).capabilities());
	}
}
