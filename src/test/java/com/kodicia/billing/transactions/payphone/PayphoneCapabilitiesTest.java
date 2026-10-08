package com.kodicia.billing.transactions.payphone;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Payphone's capability document declares only what the code does today (verified: links, status lookup by client
 * reference). REVERSAL is declared since T35a (same day, whole amount, until 20:00 Guayaquil: UNVERIFIED live, from the public
 * documentation); EXTERNAL_NOTIFICATION is declared since the notification endpoint exists (T29); BANK_CATALOG is not offered by
 * Payphone at all.
 */
class PayphoneCapabilitiesTest {

	private static PayphoneGatewayAdapter adapter(PayphoneProperties props) {
		return new PayphoneGatewayAdapter(new PayphoneApi(props), props, Clock.systemUTC());
	}

	@Test
	void theDefaultDocumentIsExactlyWhatIsImplemented() {
		GatewayCapabilities caps = adapter(new PayphoneProperties(null, 1, null, null)).capabilities();

		assertThat(caps.version()).isEqualTo(1);
		assertThat(caps.supported().keySet()).containsExactly(Capability.LINK_PAYMENT, Capability.STATUS_QUERY,
				Capability.EXTERNAL_NOTIFICATION, Capability.REVERSAL);
		assertThat(caps.parameters(Capability.LINK_PAYMENT)).containsOnly(Map.entry("linksPerMinute", 25L),
				Map.entry("ttlHoursMin", 1L), Map.entry("ttlHoursMax", 24L));
		assertThat(caps.parameters(Capability.STATUS_QUERY)).containsOnly(Map.entry("maxPerMinute", 25L));
		// T29: the notification endpoint exists; Payphone only notifies approvals and the path must end in NotificacionPago.
		assertThat(caps.parameters(Capability.EXTERNAL_NOTIFICATION)).containsOnly(Map.entry("approvalsOnly", true),
				Map.entry("pathSuffix", "NotificacionPago"));
		// T35a: a whole-amount, same-day reversal until 20:00 in Guayaquil (unverified against the live service).
		assertThat(caps.parameters(Capability.REVERSAL)).containsOnly(Map.entry("partial", false),
				Map.entry("sameDayOnly", true), Map.entry("cutoffLocalTime", "20:00"),
				Map.entry("zone", "America/Guayaquil"));
		assertThat(caps.currencies()).containsExactly("USD");
		assertThat(caps.minAmount()).isEqualByComparingTo(new BigDecimal("0.01"));
		assertThat(caps.maxAmount()).isNull();
	}

	@Test
	void whatIsNotImplementedIsNotDeclared() {
		GatewayCapabilities caps = adapter(new PayphoneProperties(null, 1, null, null)).capabilities();

		assertThat(caps.supports(Capability.PARTIAL_REFUND)).isFalse();
		assertThat(caps.supports(Capability.BANK_CATALOG)).isFalse();
		assertThat(caps.supports(Capability.DIRECT_CHARGE)).isFalse();
	}

	@Test
	void theLimitsFollowTheConfiguredProperties() {
		PayphoneProperties props = new PayphoneProperties(null, 1, Duration.ofSeconds(8), null, 10, 12);
		PayphoneGatewayAdapter adapter = adapter(props);

		assertThat(adapter.capabilities().intParameter(Capability.LINK_PAYMENT, "linksPerMinute")).hasValue(10);
		assertThat(adapter.capabilities().intParameter(Capability.STATUS_QUERY, "maxPerMinute")).hasValue(12);
		// The compatibility method is derived from the document; the on-demand interval stays Payphone's property.
		assertThat(adapter.rateLimits()).isEqualTo(new GatewayRateLimits(10, 12, Duration.ofSeconds(8)));
	}

	@Test
	void zeroMeansUnlimitedAndIsDeclaredAsZero() {
		PayphoneGatewayAdapter adapter = adapter(new PayphoneProperties(null, 1, null, null, 0, 0));

		assertThat(adapter.capabilities().intParameter(Capability.LINK_PAYMENT, "linksPerMinute")).hasValue(0);
		assertThat(adapter.rateLimits().linksPerMinute()).isZero();
		assertThat(adapter.rateLimits().statusQueriesPerMinute()).isZero();
	}
}
