package com.kodicia.billing.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;

/** The closed set of provider-call outcomes. */
class ProviderOutcomeTest {

	@Test
	void httpStatusesMapToTheBoundedOutcomes() {
		assertThat(ProviderOutcome.ofStatus(200)).isEqualTo("ok");
		assertThat(ProviderOutcome.ofStatus(204)).isEqualTo("ok");
		assertThat(ProviderOutcome.ofStatus(400)).isEqualTo("http_4xx");
		assertThat(ProviderOutcome.ofStatus(401)).isEqualTo("http_4xx");
		assertThat(ProviderOutcome.ofStatus(404)).isEqualTo("http_4xx");
		assertThat(ProviderOutcome.ofStatus(429)).isEqualTo("rate_limited");
		assertThat(ProviderOutcome.ofStatus(500)).isEqualTo("http_5xx");
		assertThat(ProviderOutcome.ofStatus(503)).isEqualTo("http_5xx");
		assertThat(ProviderOutcome.ofStatus(302)).isEqualTo("http_4xx");
	}

	@Test
	void failuresMapToTimeoutOrError() {
		assertThat(ProviderOutcome.ofFailure(new HttpTimeoutException("x"))).isEqualTo("timeout");
		assertThat(ProviderOutcome.ofFailure(new HttpConnectTimeoutException("x"))).isEqualTo("timeout");
		assertThat(ProviderOutcome.ofFailure(new IOException("wrapped", new HttpTimeoutException("x"))))
				.isEqualTo("timeout");
		assertThat(ProviderOutcome.ofFailure(new ConnectException("refused"))).isEqualTo("error");
		assertThat(ProviderOutcome.ofFailure(new IllegalStateException("x"))).isEqualTo("error");
	}
}
