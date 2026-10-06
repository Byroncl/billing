package com.kodicia.billing.configurations.domain;

/** An allowedOrigins entry is not a valid {@code scheme://host[:port]} origin (or the list is too long); mapped to 400. */
public class InvalidAllowedOriginException extends RuntimeException {

	private static final int MAX_ECHOED_LENGTH = 64;

	public InvalidAllowedOriginException(String value) {
		super("Invalid allowedOrigins entry: '" + abbreviate(value)
				+ "'. Use scheme://host[:port] with https (http only for localhost and 127.0.0.1); no path or wildcards.");
	}

	/** Message-only constructor for list-level violations. */
	public static InvalidAllowedOriginException tooMany(int max) {
		return new InvalidAllowedOriginException(max);
	}

	private InvalidAllowedOriginException(int max) {
		super("allowedOrigins accepts at most " + max + " distinct entries.");
	}

	private static String abbreviate(String value) {
		if (value == null) {
			return "null";
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < value.length() && i < MAX_ECHOED_LENGTH; i++) {
			char c = value.charAt(i);
			sb.append(c < 0x20 || c == 0x7f ? '?' : c);
		}
		return value.length() <= MAX_ECHOED_LENGTH ? sb.toString() : sb + "...";
	}
}
