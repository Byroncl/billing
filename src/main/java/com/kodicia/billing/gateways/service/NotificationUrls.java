package com.kodicia.billing.gateways.service;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The URL a provider must call to notify us, as the platform API shows it. It is built from {@code kodicia.public-base-url} (the
 * public https address of this service, NO default: when unset nothing is built and the view says what is missing) and from what the
 * gateway's adapter declares for {@link Capability#EXTERNAL_NOTIFICATION}: the shape is
 * {@code <base>/api/v1/webhooks/<gateway code in lowercase>/<endpoint key>/<pathSuffix>}. It knows no provider: the code, the key and the
 * declared suffix are all it needs. A tenant that switched the capability off has no notification either.
 *
 * <p>The property is validated at construction, so the application fails to start with a clear message (that never repeats the value,
 * which could carry credentials) when it is not an absolute https URL without user info, query or fragment.
 */
@Component
public class NotificationUrls {

	public static final String PROPERTY = "kodicia.public-base-url";

	static final String HINT_NOT_CONFIGURED = "The notification URL cannot be shown: the property " + PROPERTY
			+ " (the public https address of this service, for example https://billing.example.com) is not configured.";
	static final String HINT_NO_KEY = "No notification key yet: POST .../notification-key generates one and then this view shows the URL.";

	/** The URL, or the reason there is none; both null when the gateway has no notification at all. */
	public record Link(String url, String hint) {
	}

	/** Normalized: lowercase scheme and host, no trailing slash; null when the property is unset or blank. */
	private final String baseUrl;
	private final GatewayCapabilitySource capabilities;

	@Autowired
	public NotificationUrls(@Value("${kodicia.public-base-url:}") String baseUrl, GatewayCapabilitySource capabilities) {
		this.baseUrl = normalize(baseUrl);
		this.capabilities = capabilities;
	}

	/** True when {@value #PROPERTY} is set (and valid: an invalid value never gets here). */
	public boolean isConfigured() {
		return baseUrl != null;
	}

	/** Whether the adapter declares the capability and the tenant did not switch it off. */
	public boolean supports(TenantGateway tenantGateway) {
		return declared(tenantGateway).isPresent();
	}

	/** What the admin view shows for the gateway: the URL when it can be built, otherwise the hint that says why not. */
	public Link describe(TenantGateway tenantGateway) {
		Optional<GatewayCapabilities> declared = declared(tenantGateway);
		if (declared.isEmpty()) {
			return new Link(null, null);
		}
		if (baseUrl == null) {
			return new Link(null, HINT_NOT_CONFIGURED);
		}
		String key = tenantGateway.getNotificationKey();
		if (key == null) {
			return new Link(null, HINT_NO_KEY);
		}
		StringBuilder url = new StringBuilder(baseUrl).append("/api/v1/webhooks/")
				.append(tenantGateway.getGateway().getCode().toLowerCase(Locale.ROOT)).append('/').append(key);
		if (declared.get().parameters(Capability.EXTERNAL_NOTIFICATION).get("pathSuffix") instanceof String suffix) {
			url.append('/').append(suffix);
		}
		return new Link(url.toString(), null);
	}

	private Optional<GatewayCapabilities> declared(TenantGateway tenantGateway) {
		return capabilities.capabilitiesOf(tenantGateway.getGateway().getCode())
				.map(document -> document.without(tenantGateway.disabledCapabilities()))
				.filter(document -> document.supports(Capability.EXTERNAL_NOTIFICATION));
	}

	private static String normalize(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			URI uri = new URI(value.strip());
			if (uri.getScheme() == null || !uri.getScheme().equalsIgnoreCase("https") || uri.getHost() == null
					|| uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
				throw invalid();
			}
			String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/{2,}", "/");
			while (path.endsWith("/")) {
				path = path.substring(0, path.length() - 1);
			}
			return "https://" + uri.getHost().toLowerCase(Locale.ROOT) + (uri.getPort() >= 0 ? ":" + uri.getPort() : "") + path;
		}
		catch (URISyntaxException e) {
			throw invalid();
		}
	}

	/** Fixed text on purpose, with no cause: the configured value may hold credentials and is never echoed. */
	private static IllegalStateException invalid() {
		return new IllegalStateException(PROPERTY + " must be an absolute https URL without credentials, query or fragment, "
				+ "for example https://billing.example.com");
	}
}
