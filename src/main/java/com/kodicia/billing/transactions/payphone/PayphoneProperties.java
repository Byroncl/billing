package com.kodicia.billing.transactions.payphone;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code kodicia.gateways.payphone.*}. Application configuration only: the Payphone base URL is never tenant input.
 * Holds no credentials.
 *
 * @param baseUrl where the Payphone API lives (default the production host)
 * @param linkTtlHours how long a payment link stays valid, 1..24 hours
 * @param onDemandInterval minimum time between two on-demand status checks of the same transaction
 * @param linkHosts allowlist of hosts a returned payment URL may point to ({@code *.example.com} matches subdomains)
 * @param linksPerMinute payment links the account may create per minute (Payphone allows 30; the default stays below). Declared
 *        through the adapter: the shared link creation queue spaces link creations by it
 * @param statusPerMinute status queries the account may make per minute (declared through the adapter: the shared status-query budget is a token bucket of this rate with a burst of 5)
 * @param maxQueueWait the longest a payment may wait in the link creation queue; a longer wait is refused with a 503
 *        (declared through the adapter, default 120 seconds)
 */
@ConfigurationProperties(prefix = "kodicia.gateways.payphone")
public record PayphoneProperties(
		@DefaultValue("https://pay.payphonetodoesposible.com") String baseUrl,
		@DefaultValue("1") Integer linkTtlHours,
		@DefaultValue("3s") Duration onDemandInterval,
		@DefaultValue({ "payp.page.link", "pay.payphonetodoesposible.com", "payphone.app", "*.payphone.app" }) List<String> linkHosts,
		@DefaultValue("25") Integer linksPerMinute,
		@DefaultValue("25") Integer statusPerMinute,
		@DefaultValue("120s") Duration maxQueueWait) {

	/** Payphone accepts links valid for 1 to 24 hours. */
	static final int MIN_LINK_TTL_HOURS = 1;
	static final int MAX_LINK_TTL_HOURS = 24;
	static final int DEFAULT_PER_MINUTE = 25;
	static final Duration DEFAULT_MAX_QUEUE_WAIT = Duration.ofSeconds(120);
	static final String DEFAULT_BASE_URL = "https://pay.payphonetodoesposible.com";
	static final List<String> DEFAULT_LINK_HOSTS = List.of("payp.page.link", "pay.payphonetodoesposible.com",
			"payphone.app", "*.payphone.app");

	/** The properties without the per-minute limits (they take their defaults). */
	public PayphoneProperties(String baseUrl, Integer linkTtlHours, Duration onDemandInterval, List<String> linkHosts) {
		this(baseUrl, linkTtlHours, onDemandInterval, linkHosts, null, null, null);
	}

	/** The properties without the maximum queue wait (it takes its default). */
	public PayphoneProperties(String baseUrl, Integer linkTtlHours, Duration onDemandInterval, List<String> linkHosts,
			Integer linksPerMinute, Integer statusPerMinute) {
		this(baseUrl, linkTtlHours, onDemandInterval, linkHosts, linksPerMinute, statusPerMinute, null);
	}

	@ConstructorBinding
	public PayphoneProperties {
		linksPerMinute = linksPerMinute == null ? DEFAULT_PER_MINUTE : linksPerMinute;
		statusPerMinute = statusPerMinute == null ? DEFAULT_PER_MINUTE : statusPerMinute;
		maxQueueWait = maxQueueWait == null ? DEFAULT_MAX_QUEUE_WAIT : maxQueueWait;
		if (linksPerMinute < 0) {
			throw new IllegalArgumentException("kodicia.gateways.payphone.links-per-minute must not be negative");
		}
		if (statusPerMinute < 0) {
			throw new IllegalArgumentException("kodicia.gateways.payphone.status-per-minute must not be negative");
		}
		if (maxQueueWait.isNegative()) {
			throw new IllegalArgumentException("kodicia.gateways.payphone.max-queue-wait must not be negative");
		}
		baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.strip();
		linkTtlHours = linkTtlHours == null ? 1 : linkTtlHours;
		onDemandInterval = onDemandInterval == null ? Duration.ofSeconds(3) : onDemandInterval;
		linkHosts = linkHosts == null || linkHosts.isEmpty() ? DEFAULT_LINK_HOSTS : List.copyOf(linkHosts);
		if (linkTtlHours < MIN_LINK_TTL_HOURS || linkTtlHours > MAX_LINK_TTL_HOURS) {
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
