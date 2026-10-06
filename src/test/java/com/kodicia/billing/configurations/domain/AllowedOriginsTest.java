package com.kodicia.billing.configurations.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class AllowedOriginsTest {

	@ParameterizedTest
	@ValueSource(strings = { "https://shop.example.com", "https://example.com:8443", "https://a.b.c.example.co.uk",
			"https://localhost", "https://localhost:3000", "http://localhost", "http://localhost:5173",
			"http://127.0.0.1", "http://127.0.0.1:8080", "https://203.0.113.7", "https://xn--bcher-kva.example",
			"https://my-shop.example.com" })
	void acceptsValidOriginsUnchanged(String origin) {
		assertThat(AllowedOrigins.normalize(List.of(origin))).containsExactly(origin);
	}

	@Test
	void lowercasesSchemeAndHost() {
		assertThat(AllowedOrigins.normalize(List.of("HTTPS://Shop.Example.COM:8443")))
				.containsExactly("https://shop.example.com:8443");
	}

	@Test
	void dropsDefaultPortsBecauseBrowsersNeverSendThem() {
		assertThat(AllowedOrigins.normalize(List.of("https://shop.example.com:443")))
				.containsExactly("https://shop.example.com");
		assertThat(AllowedOrigins.normalize(List.of("http://localhost:80"))).containsExactly("http://localhost");
		assertThat(AllowedOrigins.normalize(List.of("https://shop.example.com:80")))
				.containsExactly("https://shop.example.com:80");
	}

	@Test
	void collapsesDuplicatesAfterNormalizationAndSorts() {
		assertThat(AllowedOrigins.normalize(List.of("https://b.example.com", "HTTPS://B.example.com:443",
				"https://a.example.com", "https://a.example.com")))
				.containsExactly("https://a.example.com", "https://b.example.com");
	}

	@Test
	void nullOrEmptyInputYieldsEmptySet() {
		assertThat(AllowedOrigins.normalize(null)).isEmpty();
		assertThat(AllowedOrigins.normalize(List.of())).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", " ", "example.com", "//example.com", "https://", "https:///", "ftp://example.com",
			"ws://example.com", "javascript:alert(1)", "https://example.com/", "https://example.com/path",
			"https://example.com?x=1", "https://example.com#frag", "https://example.com:", "https://example.com:0",
			"https://example.com:65536", "https://example.com:08080", "https://example.com:80a",
			"https://user@example.com", "https://user:pw@example.com", "https://*.example.com", "https://*",
			"*", "https://exa*mple.com", " https://example.com", "https://example.com ", "https://exa mple.com",
			"https://example.com\n", "https://[::1]", "https://[2001:db8::1]:8443", "https://-example.com",
			"https://example-.com", "https://exam_ple.com", "https://example..com", "https://.example.com",
			"https://example.com.", "https://ex%61mple.com", "http://example.com", "http://203.0.113.7",
			"http://localhost.example.com", "https://:8080", "null", "https://example.com:443:443",
			"https://exämple.com" })
	void rejectsInvalidOrigins(String origin) {
		assertThatThrownBy(() -> AllowedOrigins.normalize(List.of(origin)))
				.isInstanceOf(InvalidAllowedOriginException.class);
	}

	@Test
	void rejectsNullEntries() {
		List<String> withNull = Arrays.asList("https://ok.example.com", null);

		assertThatThrownBy(() -> AllowedOrigins.normalize(withNull)).isInstanceOf(InvalidAllowedOriginException.class)
				.hasMessageContaining("null");
	}

	@Test
	void rejectsOverlongHostLabelsAndTotalLength() {
		String label64 = "a".repeat(64);
		assertThatThrownBy(() -> AllowedOrigins.normalize(List.of("https://" + label64 + ".example.com")))
				.isInstanceOf(InvalidAllowedOriginException.class);
		String longHost = ("a".repeat(60) + ".").repeat(5) + "com";
		assertThatThrownBy(() -> AllowedOrigins.normalize(List.of("https://" + longHost)))
				.isInstanceOf(InvalidAllowedOriginException.class);
	}

	@Test
	void errorNamesTheOffendingValueAndTruncatesHugeOnes() {
		assertThatThrownBy(() -> AllowedOrigins.normalize(List.of("https://ok.example.com", "https://bad.example.com/x")))
				.isInstanceOf(InvalidAllowedOriginException.class).hasMessageContaining("https://bad.example.com/x");
		String huge = "https://" + "a".repeat(500) + "/x";
		assertThatThrownBy(() -> AllowedOrigins.normalize(List.of(huge)))
				.isInstanceOf(InvalidAllowedOriginException.class).hasMessageNotContaining("a".repeat(100));
	}

	@Test
	void acceptsExactlyTheMaximumNumberOfDistinctOrigins() {
		List<String> twenty = origins(AllowedOrigins.MAX_ENTRIES);

		assertThat(AllowedOrigins.MAX_ENTRIES).isEqualTo(20);
		assertThat(AllowedOrigins.normalize(twenty)).hasSize(20);
	}

	@Test
	void rejectsMoreThanTheMaximumDistinctOrigins() {
		assertThatThrownBy(() -> AllowedOrigins.normalize(origins(21))).isInstanceOf(InvalidAllowedOriginException.class)
				.hasMessageContaining("20");
	}

	@Test
	void duplicatesDoNotCountTowardsTheMaximum() {
		List<String> many = new ArrayList<>(origins(20));
		many.addAll(origins(20));

		assertThat(AllowedOrigins.normalize(many)).hasSize(20);
	}

	@Test
	void rejectsAbsurdlyLargeRawInputEarly() {
		List<String> huge = IntStream.range(0, 1001).mapToObj(i -> "https://same.example.com").toList();

		assertThatThrownBy(() -> AllowedOrigins.normalize(huge)).isInstanceOf(InvalidAllowedOriginException.class);
	}

	@ParameterizedTest
	@NullSource
	void matchesIsFalseForNullHeader(String header) {
		assertThat(AllowedOrigins.matches(List.of("https://a.example.com"), header)).isFalse();
	}

	@Test
	void matchesIsExactAndCaseInsensitiveOnTheHeader() {
		List<String> stored = List.of("https://a.example.com", "http://localhost:3000");

		assertThat(AllowedOrigins.matches(stored, "https://a.example.com")).isTrue();
		assertThat(AllowedOrigins.matches(stored, "HTTPS://A.EXAMPLE.COM")).isTrue();
		assertThat(AllowedOrigins.matches(stored, "http://localhost:3000")).isTrue();
		assertThat(AllowedOrigins.matches(stored, "https://a.example.com/")).isFalse();
		assertThat(AllowedOrigins.matches(stored, "https://a.example.com:8443")).isFalse();
		assertThat(AllowedOrigins.matches(stored, "http://a.example.com")).isFalse();
		assertThat(AllowedOrigins.matches(stored, "https://evil.a.example.com")).isFalse();
		assertThat(AllowedOrigins.matches(stored, "https://a.example.com.evil.test")).isFalse();
		assertThat(AllowedOrigins.matches(stored, "null")).isFalse();
		assertThat(AllowedOrigins.matches(stored, "")).isFalse();
		assertThat(AllowedOrigins.matches(List.of(), "https://a.example.com")).isFalse();
	}

	private static List<String> origins(int count) {
		return IntStream.range(0, count).mapToObj(i -> "https://shop" + i + ".example.com").toList();
	}
}
