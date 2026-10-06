package com.kodicia.billing.transactions.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Address classes are checked on literals only: no DNS is involved. */
class AddressPolicyTest {

	private static InetAddress ip(String literal) {
		try {
			return InetAddress.getByName(literal);
		}
		catch (UnknownHostException e) {
			throw new IllegalStateException(e);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "127.0.0.1", "127.255.255.254", "::1", "10.0.0.1", "10.255.255.255", "172.16.0.1",
			"172.31.255.255", "192.168.0.1", "192.168.255.255", "169.254.0.1", "169.254.169.254", "fe80::1",
			"fe80::abcd:1", "fc00::1", "fd12:3456:789a::1", "fdff:ffff::1", "fec0::1", "0.0.0.0", "::", "224.0.0.1",
			"239.255.255.255", "ff02::1", "ff0e::1", "255.255.255.255", "100.64.0.1", "100.127.255.255", "0.1.2.3",
			"192.0.0.1", "198.18.0.1", "198.19.255.255", "240.0.0.1",
			// IPv4-mapped IPv6 hiding a blocked IPv4 address
			"::ffff:127.0.0.1", "::ffff:10.1.2.3", "::ffff:192.168.1.1", "::ffff:169.254.169.254",
			"::ffff:7f00:1", "::ffff:a9fe:a9fe",
			// IPv4-compatible and NAT64 / 6to4 embeddings of blocked IPv4 addresses
			"::127.0.0.1", "::10.0.0.1", "64:ff9b::7f00:1", "64:ff9b::a9fe:a9fe", "64:ff9b::a00:1",
			"2002:7f00:1::1", "2002:a9fe:a9fe::1", "2002:c0a8:101::1" })
	void blockedAddressesAreRefused(String literal) {
		assertThat(AddressPolicy.isBlocked(ip(literal))).as(literal).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "8.8.8.8", "1.1.1.1", "93.184.216.34", "172.15.255.255", "172.32.0.1", "11.0.0.1",
			"169.253.1.1", "192.169.0.1", "100.63.255.255", "100.128.0.1", "198.17.255.255", "198.20.0.1",
			"2606:4700:4700::1111", "2001:4860:4860::8888", "::ffff:8.8.8.8", "64:ff9b::808:808",
			"2002:808:808::1" })
	void publicAddressesAreAllowed(String literal) {
		assertThat(AddressPolicy.isBlocked(ip(literal))).as(literal).isFalse();
	}

	@Test
	void aSetIsRefusedWhenAnySingleAddressIsBlocked() {
		assertThat(AddressPolicy.anyBlocked(List.of(ip("8.8.8.8"), ip("10.0.0.5")))).isTrue();
		assertThat(AddressPolicy.anyBlocked(List.of(ip("10.0.0.5"), ip("8.8.8.8")))).isTrue();
		assertThat(AddressPolicy.anyBlocked(List.of(ip("8.8.8.8"), ip("2606:4700:4700::1111")))).isFalse();
	}

	@Test
	void anEmptyResolutionIsTreatedAsBlocked() {
		assertThat(AddressPolicy.anyBlocked(List.of())).isTrue();
	}
}
