package com.kodicia.billing.gateways.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The notification URL of an admin view: built from {@code kodicia.public-base-url} (https only, validated at startup, no
 * default) and from what the gateway's adapter declares for {@link Capability#EXTERNAL_NOTIFICATION}. Nothing here names a provider.
 */
class NotificationUrlsTest {

	private static final String KEY = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ";

	private static GatewayCapabilitySource declaring(Map<String, Object> params) {
		return code -> code.equals("ACME") ? Optional.of(GatewayCapabilities.builder().currencies("USD")
				.support(Capability.EXTERNAL_NOTIFICATION, params).build()) : Optional.empty();
	}

	private static GatewayCapabilitySource declaringNothing() {
		return code -> Optional.of(GatewayCapabilities.builder().currencies("USD").support(Capability.LINK_PAYMENT).build());
	}

	private static TenantGateway tenantGateway(String code, String key) {
		TenantGateway tg = TenantGateway.create(1L, Gateway.create(code, code, null), "cipher");
		if (key != null) {
			tg.rotateNotificationKey(key);
		}
		return tg;
	}

	// ---- configuration ----

	@Test
	void withoutTheBaseUrlNothingIsBuiltAndTheHintSaysWhy() {
		for (String unset : new String[] { null, "", "   " }) {
			NotificationUrls urls = new NotificationUrls(unset, declaring(Map.of("pathSuffix", "Notify")));

			assertThat(urls.isConfigured()).isFalse();
			var link = urls.describe(tenantGateway("ACME", KEY));
			assertThat(link.url()).isNull();
			assertThat(link.hint()).contains("kodicia.public-base-url").contains("https");
		}
	}

	@Test
	void anHttpsBaseUrlBuildsTheUrlFromTheCodeTheKeyAndTheDeclaredSuffix() {
		NotificationUrls urls = new NotificationUrls("https://billing.example.com", declaring(Map.of("pathSuffix", "Notify")));

		var link = urls.describe(tenantGateway("ACME", KEY));

		assertThat(urls.isConfigured()).isTrue();
		assertThat(link.url()).isEqualTo("https://billing.example.com/api/v1/webhooks/acme/" + KEY + "/Notify");
		assertThat(link.hint()).isNull();
	}

	@Test
	void trailingSlashesAndAProxyPrefixAreHandled() {
		assertThat(new NotificationUrls("https://billing.example.com/", declaring(Map.of("pathSuffix", "N")))
				.describe(tenantGateway("ACME", KEY)).url())
				.isEqualTo("https://billing.example.com/api/v1/webhooks/acme/" + KEY + "/N");
		assertThat(new NotificationUrls("https://example.com/billing//", declaring(Map.of("pathSuffix", "N")))
				.describe(tenantGateway("ACME", KEY)).url())
				.isEqualTo("https://example.com/billing/api/v1/webhooks/acme/" + KEY + "/N");
		assertThat(new NotificationUrls("https://example.com:8443", declaring(Map.of("pathSuffix", "N")))
				.describe(tenantGateway("ACME", KEY)).url())
				.isEqualTo("https://example.com:8443/api/v1/webhooks/acme/" + KEY + "/N");
	}

	@Test
	void aSuffixlessDeclarationBuildsTheUrlWithoutOne() {
		NotificationUrls urls = new NotificationUrls("https://billing.example.com", declaring(Map.of("approvalsOnly", true)));

		assertThat(urls.describe(tenantGateway("ACME", KEY)).url())
				.isEqualTo("https://billing.example.com/api/v1/webhooks/acme/" + KEY);
	}

	@Test
	void aConfiguredBaseUrlWithoutAKeyYetHintsToGenerateIt() {
		NotificationUrls urls = new NotificationUrls("https://billing.example.com", declaring(Map.of("pathSuffix", "N")));

		var link = urls.describe(tenantGateway("ACME", null));

		assertThat(link.url()).isNull();
		assertThat(link.hint()).contains("notification-key");
	}

	@Test
	void aGatewayWithoutTheCapabilityGetsNeitherUrlNorHint() {
		NotificationUrls urls = new NotificationUrls("https://billing.example.com", declaringNothing());
		NotificationUrls unconfigured = new NotificationUrls("", declaringNothing());

		for (NotificationUrls candidate : List.of(urls, unconfigured)) {
			var link = candidate.describe(tenantGateway("ACME", KEY));
			assertThat(link.url()).isNull();
			assertThat(link.hint()).isNull();
			assertThat(candidate.supports(tenantGateway("ACME", KEY))).isFalse();
		}
		assertThat(new NotificationUrls("https://billing.example.com", GatewayCapabilitySource.NONE)
				.supports(tenantGateway("ACME", KEY))).as("no adapter at all").isFalse();
	}

	@Test
	void aTenantThatSwitchedTheCapabilityOffHasNoNotificationEither() {
		NotificationUrls urls = new NotificationUrls("https://billing.example.com", declaring(Map.of("pathSuffix", "N")));
		TenantGateway tg = tenantGateway("ACME", KEY);
		tg.replaceDisabledCapabilities(List.of(Capability.EXTERNAL_NOTIFICATION));

		assertThat(urls.supports(tg)).isFalse();
		assertThat(urls.describe(tg).url()).isNull();
		assertThat(urls.describe(tg).hint()).isNull();
	}

	// ---- validation of the property ----

	@Test
	void onlyAnAbsoluteHttpsUrlWithoutCredentialsQueryOrFragmentIsAccepted() {
		for (String bad : List.of("http://billing.example.com", "ftp://billing.example.com", "billing.example.com",
				"//billing.example.com", "https://", "https:///path", "https://user:pw@billing.example.com",
				"https://user@billing.example.com", "https://billing.example.com?x=1", "https://billing.example.com#frag",
				"https://billing.example.com/a?b", "HTTP://billing.example.com", "https://bill ing.example.com", "javascript:alert(1)",
				"https://billing.example.com:notaport")) {
			assertThatThrownBy(() -> new NotificationUrls(bad, GatewayCapabilitySource.NONE)).as(bad)
					.isInstanceOf(IllegalStateException.class).hasMessageContaining("kodicia.public-base-url")
					.hasMessageContaining("https");
		}
	}

	@Test
	void theFailureMessageNeverEchoesTheValue() {
		assertThatThrownBy(() -> new NotificationUrls("http://user:SUPERSECRETPW@evil-host.internal", GatewayCapabilitySource.NONE))
				.isInstanceOf(IllegalStateException.class).satisfies(e -> {
					assertThat(e.getMessage()).doesNotContain("SUPERSECRETPW").doesNotContain("evil-host");
					assertThat(e.getCause()).isNull();
				});
	}

	@Test
	void anHttpsSchemeIsCaseInsensitiveButStoredLowercase() {
		NotificationUrls urls = new NotificationUrls("HTTPS://Billing.Example.com", declaring(Map.of("pathSuffix", "N")));

		assertThat(urls.describe(tenantGateway("ACME", KEY)).url())
				.startsWith("https://billing.example.com/api/v1/webhooks/acme/");
	}

	// ---- startup ----

	@Configuration(proxyBeanMethods = false)
	static class Wiring {

		@Bean
		GatewayCapabilitySource source() {
			return GatewayCapabilitySource.NONE;
		}

		@Bean
		NotificationUrls notificationUrls(@org.springframework.beans.factory.annotation.Value("${kodicia.public-base-url:}") String base,
				GatewayCapabilitySource source) {
			return new NotificationUrls(base, source);
		}
	}

	@Test
	void theApplicationRefusesToStartWithANonHttpsBaseUrlAndStartsWithoutOne() {
		ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Wiring.class);

		runner.withPropertyValues("kodicia.public-base-url=http://billing.example.com")
				.run(context -> assertThat(context).hasFailed());
		runner.withPropertyValues("kodicia.public-base-url=").run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBean(NotificationUrls.class).isConfigured()).isFalse();
		});
		runner.run(context -> assertThat(context.getBean(NotificationUrls.class).isConfigured()).isFalse());
		runner.withPropertyValues("kodicia.public-base-url=https://billing.example.com").run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBean(NotificationUrls.class).isConfigured()).isTrue();
		});
	}
}
