package com.kodicia.billing.transactions.payphone;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code kodicia.gateways.payphone.*}. Application configuration only: the Payphone base URL is never tenant input.
 * Holds no credentials.
 *
 * @param baseUrl where the Payphone API lives (default the production host)
 * @param linkTtlHours how long a payment link stays valid, 1..24 hours
 * @param onDemandInterval minimum time between two on-demand status checks of the same transaction
 * @param linkHosts allowlist of hosts a returned payment URL may point to ({@code *.example.com} matches subdomains)
 */
@ConfigurationProperties(prefix = "kodicia.gateways.payphone")
public record PayphoneProperties(
		@DefaultValue("https://pay.payphonetodoesposible.com") String baseUrl,
		@DefaultValue("1") Integer linkTtlHours,
		@DefaultValue("3s") Duration onDemandInterval,
		@DefaultValue({ "payp.page.link", "pay.payphonetodoesposible.com", "payphone.app", "*.payphone.app" }) List<String> linkHosts) {

	static final String DEFAULT_BASE_URL = "https://pay.payphonetodoesposible.com";
	static final List<String> DEFAULT_LINK_HOSTS = List.of("payp.page.link", "pay.payphonetodoesposible.com",
			"payphone.app", "*.payphone.app");

	public PayphoneProperties {
		baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.strip();
		linkTtlHours = linkTtlHours == null ? 1 : linkTtlHours;
		onDemandInterval = onDemandInterval == null ? Duration.ofSeconds(3) : onDemandInterval;
		linkHosts = linkHosts == null || linkHosts.isEmpty() ? DEFAULT_LINK_HOSTS : List.copyOf(linkHosts);
		if (linkTtlHours < 1 || linkTtlHours > 24) {
			throw new IllegalArgumentException("kodicia.gateways.payphone.link-ttl-hours must be between 1 and 24");
		}
		if (onDemandInterval.isNegative()) {
			throw new IllegalArgumentException("kodicia.gateways.payphone.on-demand-interval must not be negative");
		}
		URI uri = URI.create(baseUrl);
		if (uri.getHost() == null || (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme()))) {
			throw new IllegalArgumentException("kodicia.gateways.payphone.base-url must be an http(s) URL");
		}
	}

	public Duration linkTtl() {
		return Duration.ofHours(linkTtlHours);
	}
}
