package com.kodicia.billing.configurations.domain;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Parser/normalizer/matcher for the per-tenant widget origin allowlist. An origin is exactly
 * {@code scheme://host[:port]}: no userinfo, path, query, fragment, trailing slash or wildcard. Hosts are DNS names
 * (ASCII/punycode) or IPv4 literals; IPv6 literals are not supported. {@code https} is required, {@code http} is
 * accepted only for {@code localhost} and {@code 127.0.0.1}. Parsing is purely syntactic (no DNS lookups).
 */
public final class AllowedOrigins {

	public static final int MAX_ENTRIES = 20;

	private static final int MAX_RAW_ENTRIES = 1000;
	private static final int MAX_LENGTH = 255;
	private static final int MAX_HOST_LENGTH = 253;
	private static final int MAX_LABEL_LENGTH = 63;

	private AllowedOrigins() {
	}

	/**
	 * Validates and normalizes (lowercase, default port dropped) the origins; duplicates collapse. Returns a sorted
	 * set. A null or empty input yields an empty set.
	 *
	 * @throws InvalidAllowedOriginException on the first invalid entry or when more than {@link #MAX_ENTRIES}
	 *         distinct entries remain
	 */
	public static Set<String> normalize(Collection<String> raw) {
		Set<String> result = new TreeSet<>();
		if (raw == null) {
			return result;
		}
		if (raw.size() > MAX_RAW_ENTRIES) {
			throw InvalidAllowedOriginException.tooMany(MAX_ENTRIES);
		}
		for (String entry : raw) {
			result.add(normalizeOne(entry));
		}
		if (result.size() > MAX_ENTRIES) {
			throw InvalidAllowedOriginException.tooMany(MAX_ENTRIES);
		}
		return result;
	}

	/**
	 * True when the (browser supplied) Origin header equals one of the stored normalized origins. The header is only
	 * lowercased: it is never parsed leniently, so anything not byte-identical to a stored entry is rejected.
	 */
	public static boolean matches(Collection<String> normalizedOrigins, String originHeader) {
		if (originHeader == null || originHeader.isEmpty() || normalizedOrigins == null) {
			return false;
		}
		return normalizedOrigins.contains(originHeader.toLowerCase(Locale.ROOT));
	}

	private static String normalizeOne(String raw) {
		if (raw == null || raw.length() > MAX_LENGTH) {
			throw new InvalidAllowedOriginException(raw);
		}
		String s = raw.toLowerCase(Locale.ROOT);
		boolean https;
		String rest;
		if (s.startsWith("https://")) {
			https = true;
			rest = s.substring("https://".length());
		} else if (s.startsWith("http://")) {
			https = false;
			rest = s.substring("http://".length());
		} else {
			throw new InvalidAllowedOriginException(raw);
		}
		String host = rest;
		String port = null;
		int colon = rest.indexOf(':');
		if (colon >= 0) {
			host = rest.substring(0, colon);
			port = rest.substring(colon + 1);
			if (!validPort(port)) {
				throw new InvalidAllowedOriginException(raw);
			}
		}
		if (!validHost(host)) {
			throw new InvalidAllowedOriginException(raw);
		}
		if (!https && !(host.equals("localhost") || host.equals("127.0.0.1"))) {
			throw new InvalidAllowedOriginException(raw);
		}
		boolean defaultPort = port != null && (https ? port.equals("443") : port.equals("80"));
		return (https ? "https://" : "http://") + host + (port == null || defaultPort ? "" : ":" + port);
	}

	private static boolean validPort(String port) {
		if (port.isEmpty() || port.length() > 5 || port.charAt(0) == '0') {
			return false;
		}
		int value = 0;
		for (int i = 0; i < port.length(); i++) {
			char c = port.charAt(i);
			if (c < '0' || c > '9') {
				return false;
			}
			value = value * 10 + (c - '0');
		}
		return value >= 1 && value <= 65535;
	}

	private static boolean validHost(String host) {
		if (host.isEmpty() || host.length() > MAX_HOST_LENGTH) {
			return false;
		}
		int start = 0;
		while (start <= host.length()) {
			int dot = host.indexOf('.', start);
			int end = dot < 0 ? host.length() : dot;
			if (!validLabel(host, start, end)) {
				return false;
			}
			if (dot < 0) {
				return true;
			}
			start = dot + 1;
		}
		return false;
	}

	private static boolean validLabel(String host, int start, int end) {
		int length = end - start;
		if (length < 1 || length > MAX_LABEL_LENGTH) {
			return false;
		}
		if (host.charAt(start) == '-' || host.charAt(end - 1) == '-') {
			return false;
		}
		for (int i = start; i < end; i++) {
			char c = host.charAt(i);
			boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
			if (!ok) {
				return false;
			}
		}
		return true;
	}
}
