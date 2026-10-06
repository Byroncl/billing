package com.kodicia.billing.transactions.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WebhookSignerTest {

	private static byte[] bytes(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	@Test
	void hmacMatchesTheRfc4231Vector() {
		assertThat(WebhookSigner.hmacSha256Hex(bytes("Jefe"), bytes("what do ya want for nothing?")))
				.isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
	}

	@Test
	void headerMatchesAKnownVectorOverTimestampDotBody() {
		// Independently computed: printf '%s' '1700000000.{"a":1}' | openssl dgst -sha256 -hmac 'whsec_test'
		assertThat(WebhookSigner.header("whsec_test", 1_700_000_000L, bytes("{\"a\":1}")))
				.isEqualTo("t=1700000000,v1=38877139021993b830af32feea6e18a8da83eb2f6e49ee50bd9e4cf4ca4d3789");
	}

	@Test
	void signatureCoversTheExactBytesSent() {
		String original = WebhookSigner.header("whsec_test", 1L, bytes("{\"a\":1}"));
		assertThat(WebhookSigner.header("whsec_test", 1L, bytes("{\"a\": 1}"))).isNotEqualTo(original);
		assertThat(WebhookSigner.header("whsec_test", 2L, bytes("{\"a\":1}"))).isNotEqualTo(original);
		assertThat(WebhookSigner.header("whsec_other", 1L, bytes("{\"a\":1}"))).isNotEqualTo(original);
	}

	@Test
	void verifyAcceptsTheGenuineHeaderAndRejectsTamperingInConstantTimeComparison() {
		byte[] body = bytes("{\"x\":\"é\"}");
		String header = WebhookSigner.header("whsec_k", 1_700_000_000L, body);
		assertThat(WebhookSigner.verify("whsec_k", header, body)).isTrue();
		assertThat(WebhookSigner.verify("whsec_k", header, bytes("{\"x\":\"e\"}"))).isFalse();
		assertThat(WebhookSigner.verify("whsec_wrong", header, body)).isFalse();
		assertThat(WebhookSigner.verify("whsec_k", header.substring(0, header.length() - 1) + "0", body)
				&& WebhookSigner.verify("whsec_k", header.substring(0, header.length() - 1) + "1", body))
				.as("a one-nibble change never verifies both ways").isFalse();
		assertThat(WebhookSigner.verify("whsec_k", "garbage", body)).isFalse();
		assertThat(WebhookSigner.verify("whsec_k", null, body)).isFalse();
		assertThat(WebhookSigner.verify("whsec_k", "t=abc,v1=00", body)).isFalse();
		assertThat(WebhookSigner.verify("whsec_k", "t=1,v1=", body)).isFalse();
	}

	@Test
	void emptySecretIsRejected() {
		assertThatThrownBy(() -> WebhookSigner.header("", 1L, bytes("{}"))).isInstanceOf(IllegalArgumentException.class);
	}
}
