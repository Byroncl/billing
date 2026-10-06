package com.kodicia.billing.transactions.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookTargetTest {

	@Test
	void parsesAnHttpsUrlWithDefaultPortAndPathAndQuery() {
		WebhookTarget t = WebhookTarget.parse("https://Hooks.Example.com/a/b?x=1&y=%20z");
		assertThat(t.host()).isEqualTo("hooks.example.com");
		assertThat(t.port()).isEqualTo(443);
		assertThat(t.pathAndQuery()).isEqualTo("/a/b?x=1&y=%20z");
		assertThat(t.hostHeader()).isEqualTo("hooks.example.com");
	}

	@Test
	void emptyPathBecomesSlashAndExplicitPortIsKept() {
		WebhookTarget t = WebhookTarget.parse("https://hooks.example.com:8443");
		assertThat(t.pathAndQuery()).isEqualTo("/");
		assertThat(t.port()).isEqualTo(8443);
		assertThat(t.hostHeader()).isEqualTo("hooks.example.com:8443");
	}

	@Test
	void ipLiteralsAreParsedSoTheyCanBeCheckedLikeResolvedHosts() {
		assertThat(WebhookTarget.parse("https://169.254.169.254/latest").host()).isEqualTo("169.254.169.254");
		WebhookTarget v6 = WebhookTarget.parse("https://[2606:4700:4700::1111]:9443/x");
		assertThat(v6.host()).isEqualTo("2606:4700:4700::1111");
		assertThat(v6.hostHeader()).isEqualTo("[2606:4700:4700::1111]:9443");
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://hooks.example.com/x", "ftp://hooks.example.com/x", "file:///etc/passwd",
			"gopher://hooks.example.com/", "javascript:alert(1)", "HTTP://hooks.example.com", "hooks.example.com/x",
			"https://", "https:///x", "https://user@hooks.example.com/x", "https://user:pw@hooks.example.com/x",
			"https://:pw@hooks.example.com/", "https://hooks.example.com:0/x", "https://hooks.example.com:65536/x",
			"https://hooks.example.com:-1/x", "https://hooks example.com/x", "https://hooks.example.com/x y",
			"https://hooks.example.com/\r\nHost: evil", "https://hooks.example.com/x\ninjected", "https://a\\@b/",
			"https://[fe80::1%25eth0]/x", "https://hooks.example.com#frag@evil.com", "", "   " })
	void rejectsUnsafeOrMalformedUrls(String url) {
		assertThatThrownBy(() -> WebhookTarget.parse(url)).isInstanceOf(InvalidWebhookUrlException.class);
	}

	@Test
	void nullIsRejectedAndTheMessageNeverEchoesTheUrl() {
		assertThatThrownBy(() -> WebhookTarget.parse(null)).isInstanceOf(InvalidWebhookUrlException.class);
		assertThatThrownBy(() -> WebhookTarget.parse("https://user:supersecret@hooks.example.com/"))
				.isInstanceOf(InvalidWebhookUrlException.class).hasMessageNotContaining("supersecret")
				.hasMessageNotContaining("hooks.example.com");
	}

	@Test
	void toStringDoesNotLeakThePathOrQuery() {
		WebhookTarget t = WebhookTarget.parse("https://hooks.example.com/token-abc123?k=secretvalue");
		assertThat(t.toString()).doesNotContain("token-abc123").doesNotContain("secretvalue");
	}
}
