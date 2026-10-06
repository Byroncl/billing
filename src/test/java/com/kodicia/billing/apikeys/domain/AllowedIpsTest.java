package com.kodicia.billing.apikeys.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AllowedIpsTest {

	@ParameterizedTest
	@CsvSource({
			"203.0.113.7, 203.0.113.7/32",
			"' 10.0.0.1 ', 10.0.0.1/32",
			"203.0.113.77/24, 203.0.113.0/24",
			"0.0.0.0/0, 0.0.0.0/0",
			"2001:db8::1, 2001:db8::1/128",
			"2001:DB8:0:0:0:0:0:1, 2001:db8::1/128",
			"2001:db8::/32, 2001:db8::/32",
			"2001:db8:1:2:3:4:5:6/128, 2001:db8:1:2:3:4:5:6/128",
			"2001:0:0:1:0:0:0:1, 2001:0:0:1::1/128",
			"::1, ::1/128",
			"::/0, ::/0",
			"::ffff:1.2.3.4, 1.2.3.4/32",
			"::ffff:1.2.3.0/120, 1.2.3.0/24",
			"::ffff:0102:0304, 1.2.3.4/32"
	})
	void normalizesEntries(String input, String expected) {
		assertThat(AllowedIps.normalize(List.of(input))).containsExactly(expected);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   ", "example.com", "localhost", "300.1.1.1", "1.2.3", "1.2.3.4.5", "01.2.3.4",
			"1.2.3.4/33", "1.2.3.4/-1", "1.2.3.4/", "1.2.3.4/abc", "1.2.3.4/24/8", "2001:db8::/129", "2001:db8:::1",
			"fe80::1%eth0", "::ffff:1.2.3.0/64", "[::1]", "1.2.3.4 5.6.7.8", "1.2.3.4,5.6.7.8", "/24", "http://1.2.3.4",
			"0x7f.0.0.1", "1.2.3.4/+8" })
	void rejectsInvalidEntriesNamingTheValue(String bad) {
		assertThatThrownBy(() -> AllowedIps.normalize(List.of("10.0.0.1", bad)))
				.isInstanceOf(InvalidAllowedIpException.class).hasMessageContaining(bad.strip().isEmpty() ? "allowedIps" : bad);
	}

	@Test
	void rejectsNullElement() {
		List<String> withNull = new ArrayList<>(Arrays.asList("10.0.0.1", null));
		assertThatThrownBy(() -> AllowedIps.normalize(withNull)).isInstanceOf(InvalidAllowedIpException.class);
	}

	@Test
	void nullAndEmptyNormalizeToEmpty() {
		assertThat(AllowedIps.normalize(null)).isEmpty();
		assertThat(AllowedIps.normalize(List.of())).isEmpty();
	}

	@Test
	void duplicatesCollapseAndResultIsSorted() {
		Set<String> result = AllowedIps.normalize(
				List.of("203.0.113.7", "203.0.113.7/32", "10.0.0.0/8", "10.1.2.3/8", "2001:db8::/32"));
		assertThat(result).containsExactly("10.0.0.0/8", "2001:db8::/32", "203.0.113.7/32");
	}

	@Test
	void atMostTwentyDistinctEntries() {
		List<String> twenty = new ArrayList<>();
		for (int i = 1; i <= 20; i++) {
			twenty.add("10.0.0." + i);
		}
		assertThat(AllowedIps.normalize(twenty)).hasSize(20);

		List<String> twentyOne = new ArrayList<>(twenty);
		twentyOne.add("10.0.0.21");
		assertThatThrownBy(() -> AllowedIps.normalize(twentyOne)).isInstanceOf(InvalidAllowedIpException.class)
				.hasMessageContaining("20");
	}

	@Test
	void duplicatesDoNotCountTowardsTheMaximum() {
		List<String> many = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			many.add("10.0.0.1");
		}
		assertThat(AllowedIps.normalize(many)).containsExactly("10.0.0.1/32");
	}

	@Test
	void matchesExactIpAndCidrRanges() {
		Set<String> entries = AllowedIps.normalize(List.of("203.0.113.7", "198.51.100.0/24"));
		assertThat(AllowedIps.matches(entries, "203.0.113.7")).isTrue();
		assertThat(AllowedIps.matches(entries, "203.0.113.8")).isFalse();
		assertThat(AllowedIps.matches(entries, "198.51.100.0")).isTrue();
		assertThat(AllowedIps.matches(entries, "198.51.100.255")).isTrue();
		assertThat(AllowedIps.matches(entries, "198.51.101.0")).isFalse();
	}

	@Test
	void matchesNonByteAlignedPrefixes() {
		Set<String> entries = AllowedIps.normalize(List.of("10.0.0.0/20", "2001:db8::/33"));
		assertThat(AllowedIps.matches(entries, "10.0.15.255")).isTrue();
		assertThat(AllowedIps.matches(entries, "10.0.16.0")).isFalse();
		assertThat(AllowedIps.matches(entries, "2001:db8:7fff::1")).isTrue();
		assertThat(AllowedIps.matches(entries, "2001:db8:8000::1")).isFalse();
	}

	@Test
	void matchesIpv6() {
		Set<String> entries = AllowedIps.normalize(List.of("2001:db8::/32", "::1"));
		assertThat(AllowedIps.matches(entries, "2001:db8:abcd::1")).isTrue();
		assertThat(AllowedIps.matches(entries, "2001:DB8::5")).isTrue();
		assertThat(AllowedIps.matches(entries, "2001:db9::1")).isFalse();
		assertThat(AllowedIps.matches(entries, "0:0:0:0:0:0:0:1")).isTrue();
		assertThat(AllowedIps.matches(entries, "::2")).isFalse();
	}

	@Test
	void ipv4MappedRemoteAddressMatchesIpv4Entries() {
		Set<String> entries = AllowedIps.normalize(List.of("203.0.113.0/24"));
		assertThat(AllowedIps.matches(entries, "::ffff:203.0.113.7")).isTrue();
		assertThat(AllowedIps.matches(entries, "0:0:0:0:0:ffff:cb00:7107")).isTrue();
		assertThat(AllowedIps.matches(entries, "::ffff:198.51.100.1")).isFalse();
	}

	@Test
	void ipv4AndIpv6NeverCrossMatch() {
		assertThat(AllowedIps.matches(AllowedIps.normalize(List.of("0.0.0.0/0")), "2001:db8::1")).isFalse();
		assertThat(AllowedIps.matches(AllowedIps.normalize(List.of("::/0")), "203.0.113.7")).isFalse();
	}

	@Test
	void unparseableOrMissingRemoteAddressNeverMatches() {
		Set<String> everything = AllowedIps.normalize(List.of("0.0.0.0/0", "::/0"));
		assertThat(AllowedIps.matches(everything, null)).isFalse();
		assertThat(AllowedIps.matches(everything, "")).isFalse();
		assertThat(AllowedIps.matches(everything, "example.com")).isFalse();
		assertThat(AllowedIps.matches(everything, "999.1.1.1")).isFalse();
	}

	@Test
	void emptyEntriesNeverMatch() {
		assertThat(AllowedIps.matches(Set.of(), "203.0.113.7")).isFalse();
	}
}
