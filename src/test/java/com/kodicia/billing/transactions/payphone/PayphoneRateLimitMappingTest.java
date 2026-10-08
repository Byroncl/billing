package com.kodicia.billing.transactions.payphone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.ProviderRateLimitedException;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The Payphone adapter tells a provider rate limit (HTTP 429) from every other failure, so the shared code can treat it as
 * transient. The failure stays a {@link PayphoneException} (nothing that used to catch it changes) and the port hook
 * {@code isRateLimited} classifies it; nothing from the response (body, token, store) is kept.
 */
class PayphoneRateLimitMappingTest {

	static final String TOKEN = "tok-SUPER-SECRET-123";
	static final String STORE = "store-SECRET-456";
	static final String CREDENTIALS = "{\"token\":\"" + TOKEN + "\",\"storeId\":\"" + STORE + "\"}";
	static final FakePayphoneServer SERVER = new FakePayphoneServer();

	final PayphoneProperties props = new PayphoneProperties(SERVER.baseUrl(), 1, Duration.ofSeconds(3), null);
	final PayphoneGatewayAdapter adapter = new PayphoneGatewayAdapter(new PayphoneApi(props), props,
			Clock.fixed(Instant.parse("2026-10-07T12:00:00Z"), ZoneOffset.UTC));

	@BeforeEach
	void reset() {
		SERVER.reset();
	}

	@AfterAll
	static void stop() {
		SERVER.stop();
	}

	private InitiationRequest request() {
		return new InitiationRequest(UUID.randomUUID(), "ABCDEFGHJKLMNP", new BigDecimal("1.00"), "USD", "x", CREDENTIALS);
	}

	private RuntimeException failureOf(Runnable call) {
		try {
			call.run();
		}
		catch (RuntimeException e) {
			return e;
		}
		throw new AssertionError("expected a failure");
	}

	@Test
	void http429OnAStatusQueryIsARateLimit() {
		SERVER.sale = r -> new Reply(429, "{\"message\":\"slow down " + TOKEN + "\"}");

		RuntimeException e = failureOf(() -> adapter.queryStatus(new ChargeQuery("R1", CREDENTIALS)));

		assertThat(e).isInstanceOf(PayphoneException.class);
		assertThat(((PayphoneException) e).isRateLimited()).isTrue();
		assertThat(((PayphoneException) e).isAuth()).isFalse();
		assertThat(adapter.isRateLimited(e)).isTrue();
		assertThat(e.getMessage()).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("slow down");
	}

	@Test
	void http429OnLinkCreationIsARateLimit() {
		SERVER.createLink = r -> new Reply(429, "{\"message\":\"slow down\"}");

		RuntimeException e = failureOf(() -> adapter.initiate(request()));

		assertThat(e).isInstanceOf(PayphoneException.class);
		assertThat(adapter.isRateLimited(e)).isTrue();
		assertThat(e.getMessage()).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("slow down");
	}

	@Test
	void everyOtherFailureIsNotARateLimit() {
		for (int status : new int[] { 400, 401, 403, 500, 502, 503 }) {
			SERVER.sale = r -> Reply.status(status);
			SERVER.createLink = r -> Reply.status(status);
			RuntimeException link = failureOf(() -> adapter.initiate(request()));
			assertThat(adapter.isRateLimited(link)).as("link HTTP " + status).isFalse();
			if (status != 400) {
				// A 400 on a status query means "no such sale yet": it is not a failure at all.
				RuntimeException query = failureOf(() -> adapter.queryStatus(new ChargeQuery("R1", CREDENTIALS)));
				assertThat(adapter.isRateLimited(query)).as("query HTTP " + status).isFalse();
			}
		}
		SERVER.sale = r -> Reply.ok("<html>");
		assertThat(adapter.isRateLimited(failureOf(() -> adapter.queryStatus(new ChargeQuery("R1", CREDENTIALS)))))
				.isFalse();
		assertThat(adapter.isRateLimited(new IllegalStateException("boom"))).isFalse();
		assertThat(adapter.isRateLimited(new PayphoneException("Payphone could not be reached"))).isFalse();
	}

	@Test
	void theSharedSignalIsRecognizedByEveryAdapterToo() {
		assertThat(adapter.isRateLimited(new ProviderRateLimitedException())).isTrue();
		assertThat(new ProviderRateLimitedException().getMessage()).isNotBlank();
		assertThatThrownBy(() -> {
			throw new ProviderRateLimitedException();
		}).isInstanceOf(RuntimeException.class);
	}
}
