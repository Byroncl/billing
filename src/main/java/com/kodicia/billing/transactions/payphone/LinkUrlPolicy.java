package com.kodicia.billing.transactions.payphone;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

/**
 * Decides whether a URL returned by the gateway may be handed to a browser: https only, no user info, and the host
 * must be an exact allowlist entry or (for {@code *.example.com} entries) a proper subdomain of it. Comparison is on the
 * parsed host, so {@code evilpayphone.app}, {@code payphone.app.evil.com} and {@code payphone.app@evil.com} never match.
 */
public final class LinkUrlPolicy {

	private final List<String> exact;
	private final List<String> suffixes;

	public LinkUrlPolicy(List<String> hosts) {
		this.exact = hosts.stream().map(h -> h.strip().toLowerCase(Locale.ROOT)).filter(h -> !h.startsWith("*.")).toList();
		this.suffixes = hosts.stream().map(h -> h.strip().toLowerCase(Locale.ROOT)).filter(h -> h.startsWith("*."))
				.map(h -> h.substring(1)).toList();
	}

	public boolean allows(String url) {
		if (url == null || url.isBlank()) {
			return false;
		}
		URI uri;
		try {
			uri = new URI(url.strip());
		}
		catch (URISyntaxException e) {
			return false;
		}
		if (uri.getScheme() == null || !"https".equals(uri.getScheme().toLowerCase(Locale.ROOT))
				|| uri.getRawUserInfo() != null) {
			return false;
		}
		String host = uri.getHost();
		if (host == null || host.isEmpty() || host.endsWith(".")) {
			return false;
		}
		host = host.toLowerCase(Locale.ROOT);
		if (exact.contains(host)) {
			return true;
		}
		for (String suffix : suffixes) {
			if (host.endsWith(suffix) && host.length() > suffix.length()) {
				return true;
			}
		}
		return false;
	}

	/** @throws PayphoneException when the URL is not allowed (the URL is not echoed) */
	public String require(String url) {
		if (!allows(url)) {
			throw new PayphoneException("Payphone returned a payment URL that is not allowed");
		}
		return url.strip();
	}
}
