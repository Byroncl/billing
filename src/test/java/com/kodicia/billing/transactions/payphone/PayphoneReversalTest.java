package com.kodicia.billing.transactions.payphone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.transactions.adapter.ReversalRequest;
import com.kodicia.billing.transactions.adapter.ReversalResult;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * The Payphone reversal (T35a) against the loopback FAKE server. UNVERIFIED against the real service: this proves our request and
 * our classification of the answers as the public documentation describes them ({@code POST /api/Reverse/Client}, body
 * {@code {clientId}}, success is the boolean {@code true}, failures {@code {message, errorCode}}), not what Payphone really does.
 */
class PayphoneReversalTest {

	static final String TOKEN = "tok-SUPER-SECRET-123";
	static final String STORE = "store-SECRET-456";
	static final String CREDENTIALS = "{\"token\":\"" + TOKEN + "\",\"storeId\":\"" + STORE + "\"}";
	static final String CLIENT_REF = "ABCDEFGHJKLMNP";
	static final FakePayphoneServer SERVER = new FakePayphoneServer();

	final PayphoneProperties props = new PayphoneProperties(SERVER.baseUrl(), 1, Duration.ofSeconds(3), null);
	final PayphoneGatewayAdapter adapter = new PayphoneGatewayAdapter(new PayphoneApi(props), props, Clock.systemUTC());
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void reset() {
		SERVER.reset();
		logs = new ListAppender<>();
		logs.start();
		((Logger) LoggerFactory.getLogger("com.kodicia")).addAppender(logs);
	}

	@AfterEach
	void detach() {
		((Logger) LoggerFactory.getLogger("com.kodicia")).detachAppender(logs);
	}

	@AfterAll
	static void stop() {
		SERVER.stop();
	}

	private static ReversalRequest request(String ref, String credentials) {
		return new ReversalRequest(UUID.randomUUID(), UUID.randomUUID(), "pp-1", ref, new BigDecimal("25.00"),
				new BigDecimal("25.00"), "USD", credentials);
	}

	private String logged() {
		StringBuilder sb = new StringBuilder();
		for (ILoggingEvent e : List.copyOf(logs.list)) {
			sb.append(e.getFormattedMessage()).append('\n');
		}
		return sb.toString();
	}

	// ---- what Payphone declares ----

	@Test
	void declaresAWholeAmountSameDayReversalUntilTwentyHundredInGuayaquil() {
		GatewayCapabilities caps = adapter.capabilities();

		assertThat(caps.supports(Capability.REVERSAL)).isTrue();
		assertThat(caps.parameters(Capability.REVERSAL)).containsOnly(Map.entry("partial", false),
				Map.entry("sameDayOnly", true), Map.entry("cutoffLocalTime", "20:00"),
				Map.entry("zone", "America/Guayaquil"));
		assertThat(caps.supports(Capability.PARTIAL_REFUND)).isFalse();
	}

	// ---- the exact request ----

	@Test
	void postsTheReversalByClientIdWithTheTenantsOwnToken() {
		ReversalResult result = adapter.reverse(request(CLIENT_REF, CREDENTIALS));

		assertThat(result).isEqualTo(ReversalResult.completed());
		assertThat(SERVER.requests).hasSize(1);
		FakePayphoneServer.Received r = SERVER.requests.get(0);
		assertThat(r.method()).isEqualTo("POST");
		assertThat(r.path()).isEqualTo("/api/Reverse/Client");
		assertThat(r.header("Authorization")).isEqualTo("Bearer " + TOKEN);
		assertThat(r.header("Content-Type")).startsWith("application/json");
		assertThat(r.body()).isEqualTo("{\"clientId\":\"" + CLIENT_REF + "\"}");
		assertThat(r.body()).doesNotContain(STORE).doesNotContain(TOKEN);
	}

	// ---- classification of the answers ----

	@Test
	void aBooleanFalseAnswerIsARejection() {
		SERVER.reverse = r -> Reply.ok("false");
		assertThat(adapter.reverse(request(CLIENT_REF, CREDENTIALS))).isEqualTo(ReversalResult.rejected());
	}

	@Test
	void anErrorCodeBodyIsARejectionWhateverTheStatusAndItsTextIsNeverKept() {
		for (Reply reply : new Reply[] { Reply.ok("{\"message\":\"secret provider text\",\"errorCode\":20}"),
				new Reply(400, "{\"message\":\"secret provider text\",\"errorCode\":20}"), Reply.status(401), Reply.status(403),
				Reply.status(404), Reply.status(409), Reply.status(422) }) {
			SERVER.reverse = r -> reply;
			assertThat(adapter.reverse(request(CLIENT_REF, CREDENTIALS))).as(reply.toString())
					.isEqualTo(ReversalResult.rejected());
		}
		assertThat(logged()).doesNotContain("secret provider text").doesNotContain(TOKEN);
	}

	@Test
	void rateLimitsServerErrorsAndUnreadableAnswersAreTransientAndThrow() {
		for (Reply reply : new Reply[] { Reply.status(429), Reply.status(408), Reply.status(500), Reply.status(502),
				Reply.status(503), Reply.ok("<html>"), Reply.ok(""), Reply.ok("[]") }) {
			SERVER.reverse = r -> reply;
			assertThatThrownBy(() -> adapter.reverse(request(CLIENT_REF, CREDENTIALS))).as(reply.toString())
					.isInstanceOf(PayphoneException.class).hasMessageNotContaining(TOKEN);
		}
	}

	@Test
	void anUnreachableProviderIsTransientAndThrowsWithAFixedText() {
		FakePayphoneServer closed = new FakePayphoneServer();
		PayphoneProperties deadProps = new PayphoneProperties(closed.baseUrl(), 1, Duration.ofSeconds(3), null);
		closed.stop();
		PayphoneGatewayAdapter dead = new PayphoneGatewayAdapter(new PayphoneApi(deadProps), deadProps, Clock.systemUTC());

		assertThatThrownBy(() -> dead.reverse(request(CLIENT_REF, CREDENTIALS))).isInstanceOf(PayphoneException.class)
				.hasMessage("Payphone could not be reached");
	}

	@Test
	void aPaymentWithoutAClientReferenceCannotBeReversedAndNothingIsSent() {
		assertThat(adapter.reverse(request(null, CREDENTIALS))).isEqualTo(ReversalResult.notSupported());
		assertThat(SERVER.requests).isEmpty();
	}

	@Test
	void unreadableCredentialsThrowBeforeAnythingIsSent() {
		assertThatThrownBy(() -> adapter.reverse(request(CLIENT_REF, "not json"))).isInstanceOf(PayphoneException.class);
		assertThat(SERVER.requests).isEmpty();
	}

	@Test
	void theRequestNeverPrintsTheCredentials() {
		assertThat(request(CLIENT_REF, CREDENTIALS).toString()).doesNotContain(TOKEN).doesNotContain(STORE);
	}
}
