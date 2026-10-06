package com.kodicia.billing.apikeys.domain;

/** An allowedIps entry is not a valid IP literal or CIDR range (or the list is too long); mapped to 400. */
public class InvalidAllowedIpException extends RuntimeException {

	private static final int MAX_ECHOED_LENGTH = 64;

	public InvalidAllowedIpException(String value) {
		super("Invalid allowedIps entry: '" + abbreviate(value) + "'. Use an IPv4/IPv6 address or CIDR range.");
	}

	/** Message-only constructor for list-level violations. */
	public static InvalidAllowedIpException tooMany(int max) {
		return new InvalidAllowedIpException(max);
	}

	private InvalidAllowedIpException(int max) {
		super("allowedIps accepts at most " + max + " distinct entries.");
	}

	private static String abbreviate(String value) {
		if (value == null) {
			return "null";
		}
		return value.length() <= MAX_ECHOED_LENGTH ? value : value.substring(0, MAX_ECHOED_LENGTH) + "...";
	}
}
