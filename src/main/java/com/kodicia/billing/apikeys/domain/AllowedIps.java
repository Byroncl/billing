package com.kodicia.billing.apikeys.domain;

import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/**
 * Parsing, normalization and matching of API key IP allowlists. Pure syntax: IPv4/IPv6 literals and CIDR ranges are
 * parsed by hand, so no DNS lookup can ever happen (hostnames are rejected).
 *
 * <p>Normalized form is {@code address/prefix}: a bare IP gets /32 or /128, host bits below the prefix are cleared,
 * IPv6 is lowercase and compressed (RFC 5952) and IPv4-mapped IPv6 ({@code ::ffff:a.b.c.d}) collapses to IPv4.
 */
public final class AllowedIps {

	public static final int MAX_ENTRIES = 20;

	/** Hard cap on raw input size, so a hostile body cannot make validation expensive. */
	private static final int MAX_RAW_ENTRIES = 1000;

	private AllowedIps() {
	}

	/**
	 * Validates and normalizes raw entries into a sorted, de-duplicated set.
	 *
	 * @param raw entries as sent by the client; {@code null} is treated as empty
	 * @throws InvalidAllowedIpException on an invalid entry or more than {@link #MAX_ENTRIES} distinct entries
	 */
	public static Set<String> normalize(Collection<String> raw) {
		Set<String> result = new TreeSet<>();
		if (raw == null) {
			return result;
		}
		if (raw.size() > MAX_RAW_ENTRIES) {
			throw InvalidAllowedIpException.tooMany(MAX_ENTRIES);
		}
		for (String entry : raw) {
			result.add(parseEntry(entry).canonical());
		}
		if (result.size() > MAX_ENTRIES) {
			throw InvalidAllowedIpException.tooMany(MAX_ENTRIES);
		}
		return result;
	}

	/** True when {@code remoteAddress} (a literal, as given by the servlet container) is inside any entry. */
	public static boolean matches(Collection<String> normalizedEntries, String remoteAddress) {
		byte[] address = parseRemote(remoteAddress);
		if (address == null) {
			return false;
		}
		for (String stored : normalizedEntries) {
			Cidr cidr;
			try {
				cidr = parseEntry(stored);
			} catch (InvalidAllowedIpException e) {
				continue; // a corrupt stored row must never widen access
			}
			if (cidr.contains(address)) {
				return true;
			}
		}
		return false;
	}

	// ---- entry parsing

	private record Cidr(byte[] address, int prefix) {

		boolean contains(byte[] candidate) {
			if (candidate.length != address.length) {
				return false;
			}
			return sameLeadingBits(candidate, address, prefix);
		}

		String canonical() {
			return (address.length == 4 ? formatIpv4(address) : formatIpv6(address)) + "/" + prefix;
		}
	}

	private static Cidr parseEntry(String raw) {
		if (raw == null) {
			throw new InvalidAllowedIpException(null);
		}
		String s = raw.strip();
		if (s.isEmpty() || s.chars().anyMatch(Character::isWhitespace)) {
			throw new InvalidAllowedIpException(raw);
		}
		int slash = s.indexOf('/');
		if (slash != s.lastIndexOf('/')) {
			throw new InvalidAllowedIpException(raw);
		}
		String addressPart = slash < 0 ? s : s.substring(0, slash);
		Integer prefix = null;
		if (slash >= 0) {
			prefix = parseDecimal(s.substring(slash + 1), 3);
			if (prefix == null) {
				throw new InvalidAllowedIpException(raw);
			}
		}
		boolean ipv6Syntax = addressPart.indexOf(':') >= 0;
		byte[] address = parseLiteral(addressPart);
		if (address == null) {
			throw new InvalidAllowedIpException(raw);
		}
		// Parsed from IPv6 syntax but collapsed to 4 bytes: an IPv4-mapped address, prefix counted over 128 bits.
		boolean mapped = ipv6Syntax && address.length == 4;
		int bits = address.length * 8;
		int effectivePrefix;
		if (prefix == null) {
			effectivePrefix = bits;
		} else if (mapped) {
			if (prefix < 96 || prefix > 128) {
				throw new InvalidAllowedIpException(raw);
			}
			effectivePrefix = prefix - 96;
		} else if (prefix > bits) {
			throw new InvalidAllowedIpException(raw);
		} else {
			effectivePrefix = prefix;
		}
		return new Cidr(maskHostBits(address, effectivePrefix), effectivePrefix);
	}

	/** Remote address from the container: a literal, optionally with an IPv6 zone id, never a hostname. */
	private static byte[] parseRemote(String remote) {
		if (remote == null) {
			return null;
		}
		String s = remote.strip();
		int zone = s.indexOf('%');
		if (zone > 0) {
			s = s.substring(0, zone);
		}
		return parseLiteral(s);
	}

	/** 4 bytes for IPv4 (incl. IPv4-mapped IPv6), 16 for IPv6, null when not a literal. */
	private static byte[] parseLiteral(String s) {
		byte[] bytes = s.indexOf(':') >= 0 ? parseIpv6(s) : parseIpv4(s);
		if (bytes != null && bytes.length == 16 && isIpv4Mapped(bytes)) {
			return new byte[] { bytes[12], bytes[13], bytes[14], bytes[15] };
		}
		return bytes;
	}

	private static boolean isIpv4Mapped(byte[] b) {
		for (int i = 0; i < 10; i++) {
			if (b[i] != 0) {
				return false;
			}
		}
		return b[10] == (byte) 0xff && b[11] == (byte) 0xff;
	}

	private static byte[] parseIpv4(String s) {
		String[] parts = s.split("\\.", -1);
		if (parts.length != 4) {
			return null;
		}
		byte[] out = new byte[4];
		for (int i = 0; i < 4; i++) {
			String p = parts[i];
			Integer v = parseDecimal(p, 3);
			if (v == null || v > 255 || (p.length() > 1 && p.charAt(0) == '0')) {
				return null; // leading zeros are ambiguous (octal in some parsers)
			}
			out[i] = (byte) (int) v;
		}
		return out;
	}

	private static byte[] parseIpv6(String input) {
		String s = input;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			boolean ok = c == ':' || c == '.' || (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
					|| (c >= 'A' && c <= 'F');
			if (!ok) {
				return null;
			}
		}
		if (s.contains(":::")) {
			return null;
		}
		int lastColon = s.lastIndexOf(':');
		String tailPart = s.substring(lastColon + 1);
		if (tailPart.indexOf('.') >= 0) { // embedded IPv4 in the last 32 bits
			byte[] v4 = parseIpv4(tailPart);
			if (v4 == null) {
				return null;
			}
			s = s.substring(0, lastColon + 1)
					+ Integer.toHexString(((v4[0] & 0xff) << 8) | (v4[1] & 0xff)) + ":"
					+ Integer.toHexString(((v4[2] & 0xff) << 8) | (v4[3] & 0xff));
		}
		int gap = s.indexOf("::");
		if (gap != s.lastIndexOf("::")) {
			return null;
		}
		int[] groups = new int[8];
		if (gap < 0) {
			int[] all = parseGroups(s);
			if (all == null || all.length != 8) {
				return null;
			}
			groups = all;
		} else {
			int[] head = parseGroups(s.substring(0, gap));
			int[] tail = parseGroups(s.substring(gap + 2));
			if (head == null || tail == null || head.length + tail.length > 7) {
				return null;
			}
			System.arraycopy(head, 0, groups, 0, head.length);
			System.arraycopy(tail, 0, groups, 8 - tail.length, tail.length);
		}
		byte[] out = new byte[16];
		for (int i = 0; i < 8; i++) {
			out[2 * i] = (byte) (groups[i] >> 8);
			out[2 * i + 1] = (byte) groups[i];
		}
		return out;
	}

	/** Colon separated 1-4 digit hex groups; an empty string is zero groups; null on any malformed group. */
	private static int[] parseGroups(String s) {
		if (s.isEmpty()) {
			return new int[0];
		}
		String[] parts = s.split(":", -1);
		int[] out = new int[parts.length];
		for (int i = 0; i < parts.length; i++) {
			String p = parts[i];
			if (p.isEmpty() || p.length() > 4) {
				return null;
			}
			int v = 0;
			for (int j = 0; j < p.length(); j++) {
				int d = Character.digit(p.charAt(j), 16);
				if (d < 0) {
					return null;
				}
				v = v * 16 + d;
			}
			out[i] = v;
		}
		return out;
	}

	/** Strict ASCII decimal of 1..maxDigits digits (no sign, no spaces); null otherwise. */
	private static Integer parseDecimal(String s, int maxDigits) {
		if (s.isEmpty() || s.length() > maxDigits) {
			return null;
		}
		int v = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c < '0' || c > '9') {
				return null;
			}
			v = v * 10 + (c - '0');
		}
		return v;
	}

	// ---- bit helpers and formatting

	private static byte[] maskHostBits(byte[] address, int prefix) {
		byte[] out = address.clone();
		for (int i = 0; i < out.length; i++) {
			int bitsKept = Math.max(0, Math.min(8, prefix - i * 8));
			int mask = bitsKept == 0 ? 0 : (0xff << (8 - bitsKept)) & 0xff;
			out[i] = (byte) (out[i] & mask);
		}
		return out;
	}

	private static boolean sameLeadingBits(byte[] a, byte[] b, int prefix) {
		for (int i = 0; i < a.length; i++) {
			int bitsChecked = Math.max(0, Math.min(8, prefix - i * 8));
			if (bitsChecked == 0) {
				break;
			}
			int mask = (0xff << (8 - bitsChecked)) & 0xff;
			if ((a[i] & mask) != (b[i] & mask)) {
				return false;
			}
		}
		return true;
	}

	private static String formatIpv4(byte[] b) {
		return (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + "." + (b[3] & 0xff);
	}

	/** RFC 5952: lowercase, leading zeros dropped, longest run (>= 2) of zero groups compressed. */
	private static String formatIpv6(byte[] b) {
		int[] g = new int[8];
		for (int i = 0; i < 8; i++) {
			g[i] = ((b[2 * i] & 0xff) << 8) | (b[2 * i + 1] & 0xff);
		}
		int bestStart = -1;
		int bestLen = 0;
		for (int i = 0; i < 8;) {
			if (g[i] != 0) {
				i++;
				continue;
			}
			int j = i;
			while (j < 8 && g[j] == 0) {
				j++;
			}
			if (j - i > bestLen) {
				bestStart = i;
				bestLen = j - i;
			}
			i = j;
		}
		if (bestLen < 2) {
			bestStart = -1;
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 8; i++) {
			if (i == bestStart) {
				sb.append("::");
				i += bestLen - 1;
				continue;
			}
			if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ':') {
				sb.append(':');
			}
			sb.append(Integer.toHexString(g[i]));
		}
		return sb.toString();
	}
}
