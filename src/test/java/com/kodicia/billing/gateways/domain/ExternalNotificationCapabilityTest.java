package com.kodicia.billing.gateways.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The parameter convention of {@link Capability#EXTERNAL_NOTIFICATION}: {@code approvalsOnly} (boolean) and
 * {@code pathSuffix} (a single URL path segment: no slash, no whitespace, at most 64 characters). Everything else is rejected.
 */
class ExternalNotificationCapabilityTest {

	private static GatewayCapabilities.Builder base() {
		return GatewayCapabilities.builder().currencies("USD");
	}

	@Test
	void theDocumentedParametersAreAccepted() {
		GatewayCapabilities caps = base().support(Capability.EXTERNAL_NOTIFICATION,
				Map.of("approvalsOnly", true, "pathSuffix", "NotificacionPago")).build();

		assertThat(caps.supports(Capability.EXTERNAL_NOTIFICATION)).isTrue();
		assertThat(caps.parameters(Capability.EXTERNAL_NOTIFICATION)).containsOnly(Map.entry("approvalsOnly", true),
				Map.entry("pathSuffix", "NotificacionPago"));
	}

	@Test
	void bothParametersAreOptionalAndNoParametersStillWork() {
		assertThat(base().support(Capability.EXTERNAL_NOTIFICATION).build().parameters(Capability.EXTERNAL_NOTIFICATION))
				.isEmpty();
		assertThat(base().support(Capability.EXTERNAL_NOTIFICATION, Map.of("approvalsOnly", false)).build()
				.parameters(Capability.EXTERNAL_NOTIFICATION)).containsOnly(Map.entry("approvalsOnly", false));
	}

	@Test
	void invalidParametersAreRejected() {
		List<Map<String, Object>> invalid = new ArrayList<>();
		invalid.add(Map.of("approvalsOnly", "yes"));
		invalid.add(Map.of("approvalsOnly", 1));
		invalid.add(Map.of("pathSuffix", 5));
		invalid.add(Map.of("pathSuffix", true));
		invalid.add(Map.of("pathSuffix", ""));
		invalid.add(Map.of("pathSuffix", "a/b"));
		invalid.add(Map.of("pathSuffix", "/NotificacionPago"));
		invalid.add(Map.of("pathSuffix", "NotificacionPago/"));
		invalid.add(Map.of("pathSuffix", "with space"));
		invalid.add(Map.of("pathSuffix", "tab\there"));
		invalid.add(Map.of("pathSuffix", "..") );
		invalid.add(Map.of("pathSuffix", "a?b"));
		invalid.add(Map.of("pathSuffix", "a#b"));
		invalid.add(Map.of("pathSuffix", "a%2Fb"));
		invalid.add(Map.of("pathSuffix", "x".repeat(65)));
		invalid.add(Map.of("secret", "x"));
		invalid.add(Map.of("path", "NotificacionPago"));
		for (Map<String, Object> params : invalid) {
			assertThatThrownBy(() -> base().support(Capability.EXTERNAL_NOTIFICATION, params).build())
					.as(params.toString()).isInstanceOf(IllegalArgumentException.class);
		}
	}

	@Test
	void theDocumentRoundTripsThroughItsStoredForm() {
		GatewayCapabilities caps = base().support(Capability.EXTERNAL_NOTIFICATION,
				Map.of("pathSuffix", "NotificacionPago", "approvalsOnly", true)).build();

		GatewayCapabilities back = GatewayCapabilities.fromDocument(caps.toStoredDocument());

		assertThat(back).isEqualTo(caps);
		assertThat(back.parameters(Capability.EXTERNAL_NOTIFICATION).get("approvalsOnly")).isEqualTo(true);
		assertThat(back.parameters(Capability.EXTERNAL_NOTIFICATION).get("pathSuffix")).isEqualTo("NotificacionPago");
	}

	@Test
	void aTenantCanSwitchItOffLikeAnyOtherCapability() {
		GatewayCapabilities caps = base().support(Capability.EXTERNAL_NOTIFICATION, Map.of("pathSuffix", "N")).build();

		assertThat(caps.without(List.of(Capability.EXTERNAL_NOTIFICATION)).supports(Capability.EXTERNAL_NOTIFICATION))
				.isFalse();
	}
}
