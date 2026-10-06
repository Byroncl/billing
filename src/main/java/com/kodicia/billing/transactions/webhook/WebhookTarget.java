package com.kodicia.billing.transactions.webhook;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * A parsed, strictly validated webhook destination: {@code https} only, no userinfo, no fragment, ASCII only (no
 * whitespace or control characters), a DNS name or IP literal host and a port in 1..65535. Purely syntactic: the
 * address checks happen on the resolved addresses. {@code pathAndQuery} is the raw (still encoded) request target.
 */
public record WebhookTarget(String host, int port, String pathAndQuery) {

	private static final String SCHEME = "https://";
	private static final int DEFAULT_PORT = 443;
	private static final int MAX_HOST_LENGTH = 253;

	/** @throws InvalidWebhookUrlException when the URL is not an acceptable webhook destination */
	public static WebhookTarget parse(String url) {
		if (url == null || !url.startsWith(SCHEME) || url.length() > 2048) {
			throw new InvalidWebhookUrlException();
		}
		for (int i = 0; i < url.length(); i++) {
			char c = url.charAt(i);
			if (c <= 0x20 || c >= 0x7f || c == '\\') {
				throw new InvalidWebhookUrlException();
			}
		}
		URI uri;
		try {
			uri = new URI(url);
		}
		catch (URISyntaxException e) {
			throw new InvalidWebhookUrlException();
		}
		String authority = uri.getRawAuthority();
		if (authority == null || authority.indexOf('@') >= 0 || uri.getRawUserInfo() != null
				|| uri.getRawFragment() != null || uri.getHost() == null) {
			throw new InvalidWebhookUrlException();
		}
		int port = uri.getPort() == -1 ? DEFAULT_PORT : uri.getPort();
		if (port < 1 || port > 65535) {
			throw new InvalidWebhookUrlException();
		}
		String host = uri.getHost().toLowerCase(Locale.ROOT);
		boolean ipv6 = host.startsWith("[") && host.endsWith("]");
		if (ipv6) {
			host = host.substring(1, host.length() - 1);
			if (!host.matches("[0-9a-f:.]+") || host.indexOf(':') < 0) {
				throw new InvalidWebhookUrlException();
			}
		}
		else if (!validDnsName(host)) {
			throw new InvalidWebhookUrlException();
		}
		String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
		String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
		return new WebhookTarget(host, port, path + query);
	}

	/** The value of the {@code Host} header: the original host (never the pinned address). */
	public String hostHeader() {
		String h = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
		return port == DEFAULT_PORT ? h : h + ":" + port;
	}

	private static boolean validDnsName(String host) {
		if (host.isEmpty() || host.length() > MAX_HOST_LENGTH || host.startsWith(".") || host.endsWith(".")) {
			return false;
		}
		for (String label : host.split("\\.", -1)) {
			if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
				return false;
			}
			for (int i = 0; i < label.length(); i++) {
				char c = label.charAt(i);
				if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
					return false;
				}
			}
		}
		return true;
	}

	/** Deliberately omits the path and query: they may carry tokens. */
	@Override
	public String toString() {
		return "WebhookTarget[host=" + host + ", port=" + port + "]";
	}
}
