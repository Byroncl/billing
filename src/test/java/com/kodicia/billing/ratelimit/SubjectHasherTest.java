package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class SubjectHasherTest {

	static final byte[] PEPPER_A = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
	static final byte[] PEPPER_B = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.US_ASCII);

	@Test
	void withoutAPepperItIsThePlainSha256TruncatedTo128BitsInUnpaddedBase64Url() throws Exception {
		byte[] digest = MessageDigest.getInstance("SHA-256").digest("alice@example.com".getBytes(StandardCharsets.UTF_8));
		String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, 16));

		SubjectHasher hasher = new SubjectHasher(null);

		assertThat(hasher.hash("alice@example.com")).isEqualTo(expected).hasSize(22);
		assertThat(hasher.peppered()).isFalse();
		assertThat(new SubjectHasher(new byte[0]).hash("alice@example.com")).isEqualTo(expected);
	}

	@Test
	void theSameSubjectAlwaysGivesTheSameHashAndDifferentSubjectsDiffer() {
		SubjectHasher hasher = new SubjectHasher(PEPPER_A);

		assertThat(hasher.hash("a")).isEqualTo(hasher.hash("a")).isNotEqualTo(hasher.hash("b"));
		assertThat(hasher.hash("a")).matches("[A-Za-z0-9_-]{22}");
	}

	@Test
	void aPepperChangesTheHashAndDifferentPeppersDiffer() {
		String plain = new SubjectHasher(null).hash("203.0.113.9");
		String a = new SubjectHasher(PEPPER_A).hash("203.0.113.9");
		String b = new SubjectHasher(PEPPER_B).hash("203.0.113.9");

		assertThat(a).isNotEqualTo(plain).isNotEqualTo(b);
		assertThat(new SubjectHasher(PEPPER_A).peppered()).isTrue();
	}

	@Test
	void theOutputNeverContainsTheSubject() {
		SubjectHasher hasher = new SubjectHasher(PEPPER_A);
		String subject = "kod_ThisIsASecretKey";

		assertThat(hasher.hash(subject)).doesNotContain("kod_").doesNotContain("Secret");
	}

	@Test
	void aNullSubjectIsAProgrammingError() {
		assertThatThrownBy(() -> new SubjectHasher(null).hash(null)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theHasherKeepsItsOwnCopyOfThePepper() {
		byte[] pepper = PEPPER_A.clone();
		SubjectHasher hasher = new SubjectHasher(pepper);
		String before = hasher.hash("x");

		Arrays.fill(pepper, (byte) 0);

		assertThat(hasher.hash("x")).isEqualTo(before);
	}
}
