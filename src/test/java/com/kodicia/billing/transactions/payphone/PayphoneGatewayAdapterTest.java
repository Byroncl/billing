package com.kodicia.billing.transactions.payphone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Payphone adapter and its HTTP client against a loopback fake server (the real API is never called). */
class PayphoneGatewayAdapterTest {

	static final String TOKEN = "tok-SUPER-SECRET-123";
	static final String STORE = "store-SECRET-456";
	static final String CREDENTIALS = "{\"token\":\"" + TOKEN + "\",\"storeId\":\"" + STORE + "\"}";
	static final Instant NOW = Instant.parse("2026-10-07T12:00:00Z");
	static final JsonMapper JSON = JsonMapper.builder().build();
	static final FakePayphoneServer SERVER = new FakePayphoneServer();

	final PayphoneProperties props = new PayphoneProperties(SERVER.baseUrl(), 1, Duration.ofSeconds(3), null);
	final PayphoneGatewayAdapter adapter = new PayphoneGatewayAdapter(new PayphoneApi(props), props,
			Clock.fixed(NOW, ZoneOffset.UTC));

	@BeforeEach
	void reset() {
		SERVER.reset();
	}

	@AfterAll
	static void stop() {
		SERVER.stop();
	}

	private static InitiationRequest request(String amount, String description) {
		return new InitiationRequest(UUID.fromString("3f0c9d1e-5b7a-4c2e-9a41-0d6f8e2b7c11"), "ABCDEFGHJKLMNP",
				new BigDecimal(amount), "USD", description, CREDENTIALS);
	}

	private JsonNode lastLinkBody() throws Exception {
		return JSON.readTree(SERVER.linkRequests().get(SERVER.linkRequests().size() - 1).body());
	}

	// ---- identity ----

	@Test
	void isTheLinkFlowAdapterForPayphone() {
		assertThat(adapter.code()).isEqualTo("PAYPHONE");
		assertThat(adapter.flow()).isEqualTo(GatewayFlow.LINK);
		assertThat(adapter.linkTtl()).isEqualTo(Duration.ofHours(1));
		assertThatThrownBy(() -> adapter.charge(null)).isInstanceOf(UnsupportedOperationException.class);
	}

	// ---- link creation: request exactness ----

	@Test
	void postsTheExactLinkRequest() throws Exception {
		InitiationResult result = adapter.initiate(request("10.05", "Order #77"));

		assertThat(SERVER.linkRequests()).hasSize(1);
		FakePayphoneServer.Received r = SERVER.linkRequests().get(0);
		assertThat(r.method()).isEqualTo("POST");
		assertThat(r.header("Authorization")).isEqualTo("Bearer " + TOKEN);
		assertThat(r.header("Content-Type")).startsWith("application/json");
		JsonNode body = JSON.readTree(r.body());
		assertThat(body.get("amount").asLong()).isEqualTo(1005);
		assertThat(body.get("amountWithoutTax").asLong()).isEqualTo(1005);
		assertThat(body.get("amountWithTax").asLong()).isZero();
		assertThat(body.get("tax").asLong()).isZero();
		assertThat(body.get("service").asLong()).isZero();
		assertThat(body.get("tip").asLong()).isZero();
		assertThat(body.get("amount").isIntegralNumber()).isTrue();
		assertThat(body.get("currency").asString()).isEqualTo("USD");
		assertThat(body.get("reference").asString()).isEqualTo("Order #77");
		assertThat(body.get("clientTransactionId").asString()).isEqualTo("ABCDEFGHJKLMNP");
		assertThat(body.get("storeId").asString()).isEqualTo(STORE);
		assertThat(body.get("additionalData").asString()).isEqualTo("txn:3f0c9d1e-5b7a-4c2e-9a41-0d6f8e2b7c11");
		assertThat(body.get("oneTime").asBoolean()).isTrue();
		assertThat(body.get("expireIn").asInt()).isEqualTo(1);
		assertThat(body.get("isAmountEditable").asBoolean()).isFalse();
		assertThat(body.propertyNames()).hasSize(14);

		assertThat(result.url()).isEqualTo("https://payp.page.link/aYu55");
		assertThat(result.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(1)));
	}

	@Test
	void expireInFollowsTheConfiguredTtl() throws Exception {
		PayphoneProperties three = new PayphoneProperties(SERVER.baseUrl(), 3, Duration.ofSeconds(3), null);
		PayphoneGatewayAdapter threeHours = new PayphoneGatewayAdapter(new PayphoneApi(three), three,
				Clock.fixed(NOW, ZoneOffset.UTC));
		InitiationResult result = threeHours.initiate(request("1.00", "x"));
		assertThat(lastLinkBody().get("expireIn").asInt()).isEqualTo(3);
		assertThat(result.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(3)));
	}

	@Test
	void ttlOutsideOneToTwentyFourHoursIsRejectedAtConfiguration() {
		assertThatThrownBy(() -> new PayphoneProperties(SERVER.baseUrl(), 0, Duration.ofSeconds(3), null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PayphoneProperties(SERVER.baseUrl(), 25, Duration.ofSeconds(3), null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(new PayphoneProperties(SERVER.baseUrl(), 24, Duration.ofSeconds(3), null).linkTtlHours())
				.isEqualTo(24);
	}

	@Test
	void centsAreExactAndSubCentIsRejected() {
		assertThat(PayphoneGatewayAdapter.toCents(new BigDecimal("10.05"))).isEqualTo(1005);
		assertThat(PayphoneGatewayAdapter.toCents(new BigDecimal("0.01"))).isEqualTo(1);
		assertThat(PayphoneGatewayAdapter.toCents(new BigDecimal("1.1"))).isEqualTo(110);
		assertThat(PayphoneGatewayAdapter.toCents(new BigDecimal("19.99"))).isEqualTo(1999);
		assertThat(PayphoneGatewayAdapter.toCents(new BigDecimal("1E+2"))).isEqualTo(10000);
		assertThat(PayphoneGatewayAdapter.toCents(new BigDecimal("10.500"))).isEqualTo(1050);
		assertThatThrownBy(() -> PayphoneGatewayAdapter.toCents(new BigDecimal("10.005")))
				.isInstanceOf(PayphoneException.class);
		assertThatThrownBy(() -> PayphoneGatewayAdapter.toCents(BigDecimal.ZERO)).isInstanceOf(PayphoneException.class);
		assertThatThrownBy(() -> adapter.initiate(request("10.005", "x"))).isInstanceOf(PayphoneException.class);
		assertThat(SERVER.requests).as("a sub-cent amount never reaches Payphone").isEmpty();
	}

	@Test
	void referenceIsTruncatedToOneHundredCharsWithPagoFallback() throws Exception {
		adapter.initiate(request("1.00", "x".repeat(250)));
		assertThat(lastLinkBody().get("reference").asString()).hasSize(100);
		adapter.initiate(request("1.00", null));
		assertThat(lastLinkBody().get("reference").asString()).isEqualTo("Pago");
		adapter.initiate(request("1.00", "   "));
		assertThat(lastLinkBody().get("reference").asString()).isEqualTo("Pago");
		assertThat(PayphoneGatewayAdapter.reference("a".repeat(99) + "😀")).doesNotContain("\uD83D");
	}

	@Test
	void additionalDataCarriesOnlyTheTransactionIdNeverTenantData() throws Exception {
		adapter.initiate(request("1.00", "Order 1"));
		String raw = SERVER.linkRequests().get(0).body();
		assertThat(lastLinkBody().get("additionalData").asString()).startsWith("txn:").hasSizeLessThanOrEqualTo(250);
		assertThat(raw).doesNotContain("metadata").doesNotContain("externalId");
	}

	@Test
	void jsonQuotedUrlAnswerIsAccepted() {
		SERVER.createLink = r -> Reply.ok("\"https://payp.page.link/quoted\"\n");
		assertThat(adapter.initiate(request("1.00", "x")).url()).isEqualTo("https://payp.page.link/quoted");
	}

	// ---- URL safety ----

	@Test
	void anUnsafeUrlFailsTheInitiation() {
		for (String url : List.of("http://payp.page.link/a", "https://evil.example.com/a", "https://evilpayphone.app/a",
				"https://payphone.app.evil.com/a", "https://payp.page.link.evil.com/a", "javascript:alert(1)",
				"https://user@evil.com/a", "ftp://payp.page.link/a", "not a url", "")) {
			SERVER.createLink = r -> Reply.ok(url);
			assertThatThrownBy(() -> adapter.initiate(request("1.00", "x"))).as(url)
					.isInstanceOf(PayphoneException.class);
		}
	}

	@Test
	void allowlistAcceptsExactHostsAndWildcardSubdomainsOnly() {
		LinkUrlPolicy policy = new LinkUrlPolicy(List.of("payp.page.link", "pay.payphonetodoesposible.com",
				"payphone.app", "*.payphone.app"));
		assertThat(policy.allows("https://payp.page.link/aYu55")).isTrue();
		assertThat(policy.allows("https://PAYP.page.link/aYu55")).isTrue();
		assertThat(policy.allows("https://pay.payphonetodoesposible.com/x?y=1")).isTrue();
		assertThat(policy.allows("https://payphone.app/x")).isTrue();
		assertThat(policy.allows("https://pay.payphone.app/x")).isTrue();
		assertThat(policy.allows("https://a.b.payphone.app/x")).isTrue();
		assertThat(policy.allows("https://evilpayphone.app/x")).isFalse();
		assertThat(policy.allows("https://payphone.app.evil.com/x")).isFalse();
		assertThat(policy.allows("https://evil.com/payphone.app")).isFalse();
		assertThat(policy.allows("https://evil.com/?h=payphone.app")).isFalse();
		assertThat(policy.allows("https://payphone.app@evil.com/x")).isFalse();
		assertThat(policy.allows("https://payphone.app:444@evil.com/x")).isFalse();
		assertThat(policy.allows("http://payphone.app/x")).isFalse();
		assertThat(policy.allows("HTTPS://payphone.app/x")).isTrue();
		assertThat(policy.allows("https://payphone.app./x")).isFalse();
		assertThat(policy.allows(null)).isFalse();
		assertThat(policy.allows("https:///x")).isFalse();
	}

	@Test
	void defaultAllowlistMatchesTheDocumentedHosts() {
		assertThat(new PayphoneProperties(SERVER.baseUrl(), 1, Duration.ofSeconds(3), null).linkHosts())
				.containsExactly("payp.page.link", "pay.payphonetodoesposible.com", "payphone.app", "*.payphone.app");
	}

	// ---- link creation: failures ----

	@Test
	void payphoneErrorsFailTheInitiationWithoutLeakingTheBody() {
		SERVER.createLink = r -> new Reply(400,
				"{\"message\":\"Validaciones fallidas\",\"errorCode\":800,\"errors\":[],\"echo\":\"" + TOKEN + "\"}");
		assertThatThrownBy(() -> adapter.initiate(request("1.00", "x"))).isInstanceOf(PayphoneException.class)
				.hasMessageNotContaining(TOKEN).hasMessageNotContaining("Validaciones");
		SERVER.createLink = r -> Reply.status(500);
		assertThatThrownBy(() -> adapter.initiate(request("1.00", "x"))).isInstanceOf(PayphoneException.class);
	}

	@Test
	void redirectsAreNotFollowed() {
		SERVER.createLink = r -> new Reply(302, "");
		assertThatThrownBy(() -> adapter.initiate(request("1.00", "x"))).isInstanceOf(PayphoneException.class);
		assertThat(SERVER.requests).hasSize(1);
	}

	@Test
	void missingOrBlankCredentialsFailBeforeAnyCall() {
		for (String bad : List.of("{}", "{\"token\":\"\",\"storeId\":\"s\"}", "{\"token\":\"t\"}", "not json",
				"{\"token\":\"t\",\"storeId\":\" \"}")) {
			InitiationRequest base = request("1.00", "x");
			InitiationRequest broken = new InitiationRequest(base.transactionPublicId(), base.clientRef(),
					base.amount(), base.currency(), base.description(), bad);
			assertThatThrownBy(() -> adapter.initiate(broken)).isInstanceOf(PayphoneException.class);
		}
		assertThat(SERVER.requests).isEmpty();
	}

	@Test
	void anUnreachableServerIsATransientFailure() {
		PayphoneProperties dead = new PayphoneProperties("http://127.0.0.1:1", 1, Duration.ofSeconds(3), null);
		PayphoneGatewayAdapter offline = new PayphoneGatewayAdapter(new PayphoneApi(dead), dead,
				Clock.fixed(NOW, ZoneOffset.UTC));
		assertThatThrownBy(() -> offline.initiate(request("1.00", "x"))).isInstanceOf(PayphoneException.class);
		assertThatThrownBy(() -> offline.queryStatus(new ChargeQuery("REF", CREDENTIALS)))
				.isInstanceOf(PayphoneException.class);
	}

	// ---- status query ----

	private Optional<ChargeResult> query(String ref) {
		return adapter.queryStatus(new ChargeQuery(ref, CREDENTIALS));
	}

	@Test
	void queriesTheSaleByClientRefWithTheBearerToken() {
		SERVER.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":987654}");
		Optional<ChargeResult> result = query("ABCDEFGHJKLMNP");
		FakePayphoneServer.Received r = SERVER.saleRequests().get(0);
		assertThat(r.method()).isEqualTo("GET");
		assertThat(r.path()).isEqualTo("/api/Sale/client/ABCDEFGHJKLMNP");
		assertThat(r.header("Authorization")).isEqualTo("Bearer " + TOKEN);
		assertThat(result).hasValue(ChargeResult.approved("987654", "3"));
	}

	@Test
	void mapsApprovedCanceledAndPending() {
		SERVER.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionId\":\"abc\"}");
		assertThat(query("R1")).hasValue(ChargeResult.approved("abc", "3"));
		SERVER.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionStatus\":\"Canceled\",\"transactionId\":55}");
		assertThat(query("R1")).hasValue(ChargeResult.canceled("55", "2"));
		SERVER.sale = r -> Reply.ok("{\"statusCode\":1,\"transactionStatus\":\"Pending\"}");
		assertThat(query("R1")).isEmpty();
	}

	@Test
	void payphoneNeverProducesDeclinedBecauseItsCanceledDoesNotSeparateCustomerFromBank() {
		for (String body : new String[] { "{\"statusCode\":2}", "{\"transactionStatus\":\"Canceled\"}",
				"{\"transactionStatus\":\"Cancelled\"}", "{\"transactionStatus\":\"Declined\"}",
				"{\"transactionStatus\":\"Rejected\"}" }) {
			SERVER.sale = r -> Reply.ok(body);
			ChargeResult result = query("R1").orElseThrow();
			assertThat(result.outcome()).as(body).isEqualTo(ChargeResult.Outcome.CANCELED);
			assertThat(result.providerStatus()).as(body).isEqualTo("2");
		}
	}

	@Test
	void theProviderStatusIsAFixedShortCodeNeverProviderText() {
		SERVER.sale = r -> Reply.ok("{\"statusCode\":3,\"transactionStatus\":\"Approved " + TOKEN
				+ "\",\"transactionId\":1}");
		assertThat(query("R1").orElseThrow().providerStatus()).isEqualTo("3").doesNotContain(TOKEN);
	}

	@Test
	void toleratesStatusTextOnlyKeyCaseArraysAndStringCodes() {
		SERVER.sale = r -> Reply.ok("{\"transactionStatus\":\"Approved\",\"transactionId\":7}");
		assertThat(query("R1")).hasValue(ChargeResult.approved("7", "3"));
		SERVER.sale = r -> Reply.ok("{\"transactionStatus\":\"Canceled\"}");
		assertThat(query("R1")).hasValue(ChargeResult.canceled(null, "2"));
		SERVER.sale = r -> Reply.ok("{\"StatusCode\":3,\"TransactionId\":8}");
		assertThat(query("R1")).hasValue(ChargeResult.approved("8", "3"));
		SERVER.sale = r -> Reply.ok("{\"statusCode\":\"3\",\"transactionId\":9}");
		assertThat(query("R1")).hasValue(ChargeResult.approved("9", "3"));
		SERVER.sale = r -> Reply.ok("[{\"statusCode\":3,\"transactionId\":10}]");
		assertThat(query("R1")).hasValue(ChargeResult.approved("10", "3"));
		SERVER.sale = r -> Reply.ok("{\"statusCode\":99,\"transactionStatus\":\"Strange\"}");
		assertThat(query("R1")).isEmpty();
		SERVER.sale = r -> Reply.ok("{}");
		assertThat(query("R1")).isEmpty();
	}

	@Test
	void notFoundMeansStillWaiting() {
		SERVER.sale = r -> Reply.status(404);
		assertThat(query("R1")).isEmpty();
		SERVER.sale = r -> new Reply(400, "{\"message\":\"x\"}");
		assertThat(query("R1")).isEmpty();
	}

	@Test
	void serverErrorsAndGarbageAreTransientFailures() {
		for (Reply reply : List.of(Reply.status(500), Reply.status(503), Reply.status(429), Reply.ok("<html>"),
				Reply.ok(""))) {
			SERVER.sale = r -> reply;
			assertThatThrownBy(() -> query("R1")).as(reply.toString()).isInstanceOf(PayphoneException.class);
		}
	}

	@Test
	void unauthorizedIsAnAuthFailureLoggedOnceWithoutTheToken() {
		Logger logger = (Logger) LoggerFactory.getLogger(PayphoneApi.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			SERVER.sale = r -> Reply.status(401);
			assertThatThrownBy(() -> query("R1")).isInstanceOf(PayphoneException.class)
					.hasMessageNotContaining(TOKEN).satisfies(e -> assertThat(((PayphoneException) e).isAuth()).isTrue());
			SERVER.createLink = r -> Reply.status(403);
			assertThatThrownBy(() -> adapter.initiate(request("1.00", "x"))).isInstanceOf(PayphoneException.class);
			assertThat(appender.list).hasSize(2);
			for (ILoggingEvent event : appender.list) {
				assertThat(event.getFormattedMessage()).doesNotContain(TOKEN).doesNotContain(STORE)
						.containsIgnoringCase("configuration");
				assertThat(event.getThrowableProxy()).isNull();
			}
		}
		finally {
			logger.detachAppender(appender);
		}
	}

	@Test
	void nothingSecretAppearsInToStringsOrMessages() {
		InitiationRequest request = request("1.00", "x");
		assertThat(request.toString()).doesNotContain(TOKEN).doesNotContain(STORE);
		assertThat(props.toString()).doesNotContain(TOKEN);
		assertThat(adapter.toString()).doesNotContain(TOKEN).doesNotContain(STORE);
		SERVER.sale = r -> Reply.status(500);
		assertThatThrownBy(() -> query("R1")).hasMessageNotContaining(TOKEN).hasMessageNotContaining(STORE);
	}

	// ---- short reference ----

	@Test
	void shortRefsAreFourteenUppercaseBase32CharsAndUnique() {
		Set<String> seen = new HashSet<>();
		for (int i = 0; i < 20_000; i++) {
			String ref = ClientRefs.generate();
			assertThat(ref).hasSize(14).matches("[A-Z2-7]{14}");
			assertThat(ref.length()).isLessThanOrEqualTo(15);
			assertThat(seen.add(ref)).as("collision at " + i).isTrue();
		}
	}
}
