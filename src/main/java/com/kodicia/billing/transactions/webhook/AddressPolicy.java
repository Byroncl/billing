package com.kodicia.billing.transactions.webhook;

import java.net.InetAddress;
import java.util.Collection;

/**
 * SSRF guard: which resolved addresses a webhook may never be sent to. Blocks loopback, unspecified, private
 * (RFC 1918, CGNAT, ULA fc00::/7), link-local (including the 169.254.169.254 metadata address), site-local,
 * multicast, reserved and documentation ranges, and IPv6 forms that embed an IPv4 address (IPv4-mapped,
 * IPv4-compatible, NAT64 and 6to4) when that embedded address is itself blocked. Works on addresses, never on
 * host names, so odd literal spellings ("127.1", "2130706433") are judged by what they resolve to.
 */
public final class AddressPolicy {

	private AddressPolicy() {
	}

	/** True when any address is blocked, or when there is nothing to connect to. */
	public static boolean anyBlocked(Collection<InetAddress> addresses) {
		if (addresses == null || addresses.isEmpty()) {
			return true;
		}
		return addresses.stream().anyMatch(AddressPolicy::isBlocked);
	}

	public static boolean isBlocked(InetAddress address) {
		byte[] b = address.getAddress();
		if (b.length == 4) {
			return blockedV4(b[0] & 0xff, b[1] & 0xff, b[2] & 0xff, b[3] & 0xff);
		}
		if (b.length != 16) {
			return true;
		}
		if (zero(b, 0, 10) && u(b[10]) == 0xff && u(b[11]) == 0xff) {
			return blockedV4(u(b[12]), u(b[13]), u(b[14]), u(b[15]));
		}
		if (zero(b, 0, 12)) {
			// ::/96 covers the unspecified address, loopback and the deprecated IPv4-compatible form.
			return true;
		}
		if (u(b[0]) == 0x00 && u(b[1]) == 0x64 && u(b[2]) == 0xff && u(b[3]) == 0x9b) {
			if (zero(b, 4, 12)) {
				return blockedV4(u(b[12]), u(b[13]), u(b[14]), u(b[15]));
			}
			return true; // 64:ff9b:1::/48 local-use NAT64
		}
		if (u(b[0]) == 0x20 && u(b[1]) == 0x02) {
			return blockedV4(u(b[2]), u(b[3]), u(b[4]), u(b[5]));
		}
		if (u(b[0]) == 0x20 && u(b[1]) == 0x01 && u(b[2]) == 0x00 && u(b[3]) == 0x00) {
			return true; // Teredo
		}
		if (u(b[0]) == 0x20 && u(b[1]) == 0x01 && u(b[2]) == 0x0d && u(b[3]) == 0xb8) {
			return true; // documentation
		}
		if (u(b[0]) == 0x01 && zero(b, 1, 8)) {
			return true; // 100::/64 discard-only
		}
		if (u(b[0]) == 0xff) {
			return true; // multicast
		}
		if ((u(b[0]) & 0xfe) == 0xfc) {
			return true; // fc00::/7 unique local
		}
		if (u(b[0]) == 0xfe && (u(b[1]) & 0xc0) >= 0x80) {
			return true; // fe80::/10 link-local and fec0::/10 site-local
		}
		return false;
	}

	private static boolean blockedV4(int a, int b, int c, int d) {
		return a == 0 // "this" network, 0.0.0.0
				|| a == 10
				|| a == 127
				|| (a == 100 && b >= 64 && b <= 127) // CGNAT
				|| (a == 169 && b == 254) // link-local and cloud metadata
				|| (a == 172 && b >= 16 && b <= 31)
				|| (a == 192 && b == 168)
				|| (a == 192 && b == 0 && (c == 0 || c == 2)) // IETF protocol assignments, documentation
				|| (a == 198 && (b == 18 || b == 19)) // benchmarking
				|| (a == 198 && b == 51 && c == 100) // documentation
				|| (a == 203 && b == 0 && c == 113) // documentation
				|| a >= 224; // multicast, reserved and broadcast
	}

	private static boolean zero(byte[] b, int from, int to) {
		for (int i = from; i < to; i++) {
			if (b[i] != 0) {
				return false;
			}
		}
		return true;
	}

	private static int u(byte value) {
		return value & 0xff;
	}
}
