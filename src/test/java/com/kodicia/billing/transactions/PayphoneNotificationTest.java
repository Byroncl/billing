package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.PaymentVerifyJobHandler;
import com.kodicia.billing.transactions.service.ProviderHints;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Payphone's external notification (T29) over the real stack: the public endpoint, every documented answer code, and the
 * rule that a notification is only a HINT. The fake Payphone server confirms (or does not) and the clock is moved by hand.
 * A notification never approves anything by itself: it only makes the VERIFY job of the transaction due now, and the status
 * comes from the server-to-server query made with the tenant's own token.
 */
public class PayphoneNotificationTest extends QueueTestSupport {

	static final String PATH = "/api/v1/webhooks/payphone/%s/NotificacionPago";
	static final String OK = "{\"Response\":true,\"ErrorCode\":\"000\"}";
	static final String APPROVED = "{\"statusCode\":3,\"transactionStatus\":\"Approved\",\"transactionId\":424242}";
	static final String PENDING = "{\"statusCode\":1}";
	/** Personal data that must never be stored, logged or answered. Every value carries the same marker. */
	static final String PII = "PIISENT";

	@Autowired
	ProviderHints hints;

	private static final SecureRandom RANDOM = new SecureRandom();

	/** A fresh endpoint key (43 URL-safe characters, as the application generates them). */
	static String newKey() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/** A Payphone merchant whose gateway has the given notification key. */
	Merchant payphone(String key) {
		Merchant m = payphoneMerchant();
		TenantGateway tg = m.tenantGateway();
		tg.rotateNotificationKey(key);
		tenantGateways.saveAndFlush(tg);
		return m;
	}

	record Tx(Long id, String ref, Seeded seeded) {
	}

	/** Pays a session: the transaction is AWAITING_PAYMENT with its link and its VERIFY job (first run in 5 s). */
	Tx pay(Merchant m) throws Exception {
		Paid paid = payOnce(m);
		Long id = transactionIdOf(paid.seeded());
		String ref = jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class, id);
		return new Tx(id, ref, paid.seeded());
	}

	static String body(String ref, int statusCode) {
		return "{\"ClientTransactionId\":\"" + ref + "\",\"StatusCode\":" + statusCode + ",\"TransactionStatus\":\"Approved\"}";
	}

	/** What the real Payphone sends, with every field and several personal ones. */
	static String realisticPayload(String ref, String storeId) {
		return "{\"Amount\":1500,\"AuthorizationCode\":\"" + PII + "AUTH-W12345\",\"ClientTransactionId\":\"" + ref
				+ "\",\"StatusCode\":3,\"TransactionStatus\":\"Approved\",\"StoreId\":\"" + storeId
				+ "\",\"TransactionId\":98765432,\"PhoneNumber\":\"+59399" + PII + "01\",\"Email\":\"buyer." + PII
				+ "@pii-example.test\",\"CardType\":\"Credit\",\"Bin\":\"" + PII + "411111\",\"LastDigits\":\"1111\","
				+ "\"CardBrand\":\"" + PII + "BRAND\",\"CardBrandCode\":\"VI\",\"Document\":\"" + PII
				+ "1710034065\",\"Currency\":\"USD\",\"Reference\":\"" + PII + "REF\",\"AdditionalData\":\"" + PII
				+ "ADD\",\"Products\":[{\"Name\":\"" + PII + "PRODUCT\",\"Quantity\":1}],\"Taxes\":[]}";
	}

	/** The answer of one notification. */
	record Answer(int status, String contentType, String raw, JsonNode json) {

		List<String> keys() {
			return names(json);
		}
	}

	Answer notify(String key, String body) throws Exception {
		return notify(key, body, null);
	}

	Answer notify(String key, String body, org.springframework.http.HttpHeaders headers) throws Exception {
		var request = post(String.format(PATH, key)).contentType(MediaType.APPLICATION_JSON)
				.content(body.getBytes(StandardCharsets.UTF_8));
		if (headers != null) {
			request = request.headers(headers);
		}
		MvcResult result = mvc.perform(request).andReturn();
		String raw = result.getResponse().getContentAsString();
		JsonNode node = null;
		try {
			node = json.readTree(raw);
		}
		catch (RuntimeException e) {
			// Not JSON: the assertions on keys and shape fail with the raw text.
		}
		return new Answer(result.getResponse().getStatus(), result.getResponse().getContentType(), raw, node);
	}

	private void assertAnswer(Answer a, boolean response, String code) {
		assertThat(a.status()).as("HTTP status of the answer " + a.raw()).isEqualTo(200);
		assertThat(a.contentType()).startsWith("application/json");
		assertThat(a.json()).as(a.raw()).isNotNull();
		assertThat(a.keys()).as("exact keys, exact casing").containsExactly("Response", "ErrorCode");
		assertThat(a.json().get("Response").isBoolean()).isTrue();
		assertThat(a.json().get("Response").asBoolean()).isEqualTo(response);
		assertThat(a.json().get("ErrorCode").asString()).isEqualTo(code);
		assertThat(a.raw()).contains("\"Response\"").contains("\"ErrorCode\"");
	}

	private Instant nextAttempt(Long id) {
		return instantOf("select next_attempt_at from outbox_jobs where type = 'VERIFY' and aggregate_id = ?", id);
	}

	private long notifiedEvents(Long id) {
		return eventTypes(id).stream().filter("PROVIDER_NOTIFIED"::equals).count();
	}

	// ---- the answer codes ----

	@Test
	void anInFlightTransactionAnswersSuccessWithTheExactShape() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);

		Answer a = notify(key, body(tx.ref(), 3));

		assertAnswer(a, true, "000");
		assertThat(a.raw().replace(" ", "")).isEqualTo(OK);
	}

	@Test
	void anUnknownEndpointKeyAnswers666() throws Exception {
		payphone(newKey());

		assertAnswer(notify(newKey(), body("ABCDEFGHIJKLMN", 3)), false, "666");
		assertAnswer(notify("short", body("ABCDEFGHIJKLMN", 3)), false, "666");
	}

	@Test
	void aMalformedBodyOnAnUnknownKeyIsStillAnUnknownKey() throws Exception {
		assertAnswer(notify(newKey(), "{not json"), false, "666");
	}

	@Test
	void aDisabledTenantGatewayAnswers777() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		TenantGateway tg = m.tenantGateway();
		tg.disable();
		tenantGateways.saveAndFlush(tg);
		long eventsBefore = eventTypes(tx.id()).size();

		assertAnswer(notify(key, body(tx.ref(), 3)), false, "777");

		assertThat(eventTypes(tx.id())).hasSize((int) eventsBefore);
		assertThat(nextAttempt(tx.id())).as("nothing was touched").isNotNull().isAfter(clock.instant());
	}

	@Test
	void anInactiveCatalogGatewayAnswers777() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		jdbc.update("update gateways set is_active = false where id = ?", m.gateway().getId());
		sync();
		try {
			assertAnswer(notify(key, body(tx.ref(), 3)), false, "777");
		}
		finally {
			jdbc.update("update gateways set is_active = true where id = ?", m.gateway().getId());
		}
	}

	@Test
	void malformedJsonAnswers111() throws Exception {
		String key = newKey();
		payphone(key);

		for (String bad : List.of("{", "not json", "", "   ", "[1,2]", "\"text\"", "42", "null", "{\"a\":1}x",
				"{\"ClientTransactionId\":", "{\"ClientTransactionId\":\"ABC\",}")) {
			assertAnswer(notify(key, bad), false, "111");
		}
	}

	@Test
	void aBodyOverTheCapAnswers111AndOneAtTheCapIsRead() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		String head = "{\"ClientTransactionId\":\"" + tx.ref() + "\",\"StatusCode\":3,\"AdditionalData\":\"";
		String tail = "\"}";
		int cap = 16 * 1024;
		String atCap = head + "x".repeat(cap - head.length() - tail.length()) + tail;
		String overCap = head + "x".repeat(cap - head.length() - tail.length() + 1) + tail;
		assertThat(atCap.getBytes(StandardCharsets.UTF_8)).hasSize(cap);

		assertAnswer(notify(key, overCap), false, "111");
		assertThat(notifiedEvents(tx.id())).as("an oversized body is dropped unread").isZero();
		assertAnswer(notify(key, atCap), true, "000");
		assertThat(notifiedEvents(tx.id())).isEqualTo(1);
	}

	@Test
	void aMissingOrBlankClientReferenceAnswers444() throws Exception {
		String key = newKey();
		payphone(key);

		for (String bad : List.of("{}", "{\"StatusCode\":3}", "{\"ClientTransactionId\":\"\"}",
				"{\"ClientTransactionId\":\"   \"}", "{\"ClientTransactionId\":null}",
				"{\"ClientTransactionId\":123}", "{\"ClientTransactionId\":{\"a\":1}}", "{\"ClientTransactionId\":[\"x\"]}")) {
			assertAnswer(notify(key, bad), false, "444");
		}
	}

	@Test
	void keysAreCaseInsensitiveAndUnknownFieldsAreIgnored() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);

		Answer a = notify(key, "{\"clienttransactionid\":\"" + tx.ref() + "\",\"STATUSCODE\":3,\"Surprise\":{\"deep\":[1,2,{\"x\":null}]},"
				+ "\"Another\":\"value\"}");

		assertAnswer(a, true, "000");
		assertThat(notifiedEvents(tx.id())).isEqualTo(1);
		assertThat(jdbc.queryForObject("select provider_status from transaction_events where transaction_id = ? "
				+ "and event_type = 'PROVIDER_NOTIFIED'", String.class, tx.id())).isEqualTo("3");
	}

	@Test
	void anUnknownTransactionAnswersTheSameSuccessAsAKnownOne() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		long eventsBefore = eventTypes(tx.id()).size();

		Answer unknown = notify(key, body("NOSUCHREF00001", 3));
		Answer known = notify(key, body(tx.ref(), 3));

		assertAnswer(unknown, true, "000");
		assertThat(unknown.raw()).as("no way to tell whether a reference exists").isEqualTo(known.raw());
		assertThat(unknown.status()).isEqualTo(known.status());
		assertThat(unknown.contentType()).isEqualTo(known.contentType());
		assertThat(eventTypes(tx.id())).hasSize((int) eventsBefore + 1);
	}

	@Test
	void anOverlongClientReferenceIsAnUnknownTransactionNotAnError() throws Exception {
		String key = newKey();
		payphone(key);

		assertAnswer(notify(key, body("R".repeat(5000), 3)), true, "000");
	}

	// ---- the hint-only effect ----

	@Test
	void aNotificationNeverApprovesAnythingItOnlyMakesTheVerifyJobDueNow() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.ok(APPROVED);
		PAYPHONE.requests.clear();
		assertThat(nextAttempt(tx.id())).as("the first check is due 5 s after the pay").isEqualTo(t0.plusSeconds(5));

		Answer a = notify(key, body(tx.ref(), 3));

		assertAnswer(a, true, "000");
		assertThat(PAYPHONE.requests).as("no Payphone call inside the request").isEmpty();
		assertThat(statusOfId(tx.id())).as("a hint alone approves nothing").isEqualTo("AWAITING_PAYMENT");
		assertThat(nextAttempt(tx.id())).as("due now").isEqualTo(t0);
		assertThat(jobCount("VERIFY", tx.id())).as("still one job per transaction").isEqualTo(1);
		assertThat(eventRows(tx.id())).containsExactly("CREATED|-|WIDGET|->PENDING",
				"LINK_CREATED|-|WIDGET|PENDING>AWAITING_PAYMENT",
				"PROVIDER_NOTIFIED|-|NOTIFICATION|AWAITING_PAYMENT>AWAITING_PAYMENT");

		runWorkerAt(t0);

		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(PAYPHONE.saleRequests().get(0).path()).isEqualTo("/api/Sale/client/" + tx.ref());
		assertThat(PAYPHONE.saleRequests().get(0).header("Authorization")).isEqualTo("Bearer " + TOKEN);
		assertThat(statusOfId(tx.id())).isEqualTo("APPROVED");
		assertThat(eventRows(tx.id())).containsExactly("CREATED|-|WIDGET|->PENDING",
				"LINK_CREATED|-|WIDGET|PENDING>AWAITING_PAYMENT",
				"PROVIDER_NOTIFIED|-|NOTIFICATION|AWAITING_PAYMENT>AWAITING_PAYMENT",
				"APPROVED|PROVIDER_APPROVED|NOTIFICATION|AWAITING_PAYMENT>APPROVED");
		assertThat(jobCount("WEBHOOK", tx.id())).as("the merchant webhook is queued once").isEqualTo(1);
	}

	@Test
	void aForgedApprovalNotificationCannotApproveWhenPayphoneSaysPending() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.ok(PENDING);

		notify(key, body(tx.ref(), 3));
		runWorkerAt(t0);

		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(statusOfId(tx.id())).isEqualTo("AWAITING_PAYMENT");
		assertThat(eventTypes(tx.id())).doesNotContain("APPROVED");
		assertThat(jobCount("WEBHOOK", tx.id())).isZero();
	}

	@Test
	void aForgedApprovalNotificationCannotApproveWhenPayphoneKnowsNoSuchSale() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.status(404);

		notify(key, body(tx.ref(), 3));
		runWorkerAt(t0);

		assertThat(statusOfId(tx.id())).isEqualTo("AWAITING_PAYMENT");
	}

	@Test
	void aCancelNotificationIsAlsoOnlyAHintAndRecordsTheFixedCode() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.ok("{\"statusCode\":2,\"transactionStatus\":\"Canceled\",\"transactionId\":7}");

		notify(key, body(tx.ref(), 2));
		assertThat(statusOfId(tx.id())).isEqualTo("AWAITING_PAYMENT");
		runWorkerAt(t0);

		assertThat(statusOfId(tx.id())).isEqualTo("CANCELED");
		assertThat(eventRows(tx.id())).contains("PROVIDER_NOTIFIED|-|NOTIFICATION|AWAITING_PAYMENT>AWAITING_PAYMENT",
				"CANCELED|PROVIDER_CANCELED|NOTIFICATION|AWAITING_PAYMENT>CANCELED");
		assertThat(jdbc.queryForObject("select provider_status from transaction_events where transaction_id = ? "
				+ "and event_type = 'PROVIDER_NOTIFIED'", String.class, tx.id())).isEqualTo("2");
	}

	@Test
	void onlyTheFixedStatusCodesAreKeptAnythingElseIsAbsent() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);

		notify(key, "{\"ClientTransactionId\":\"" + tx.ref() + "\",\"StatusCode\":\"" + PII + "approved\"}");

		assertThat(notifiedEvents(tx.id())).isEqualTo(1);
		assertThat(jdbc.queryForObject("select provider_status from transaction_events where transaction_id = ? "
				+ "and event_type = 'PROVIDER_NOTIFIED'", String.class, tx.id())).isNull();
	}

	@Test
	void duplicatesAndReplaysAreIdempotent() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.ok(APPROVED);
		notify(key, body(tx.ref(), 3));
		runWorkerAt(t0);
		List<String> events = eventRows(tx.id());
		assertThat(statusOfId(tx.id())).isEqualTo("APPROVED");
		PAYPHONE.requests.clear();

		for (int i = 0; i < 5; i++) {
			assertAnswer(notify(key, body(tx.ref(), 3)), true, "000");
			assertAnswer(notify(key, body(tx.ref(), 2)), true, "000");
		}
		runWorkerAt(t0.plusSeconds(60));

		assertThat(eventRows(tx.id())).as("no second event of any kind").isEqualTo(events);
		assertThat(jobCount("WEBHOOK", tx.id())).as("no second merchant webhook").isEqualTo(1);
		assertThat(PAYPHONE.saleRequests()).as("no further query").isEmpty();
		assertThat(statusOfId(tx.id())).isEqualTo("APPROVED");
	}

	@Test
	void aTransactionThatIsAlreadyFinalAnswersSuccessAndNothingIsDone() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		jdbc.update("update transactions set status = 'EXPIRED' where id = ?", tx.id());
		sync();
		List<String> events = eventRows(tx.id());

		assertAnswer(notify(key, body(tx.ref(), 3)), true, "000");

		assertThat(eventRows(tx.id())).isEqualTo(events);
		assertThat(statusOfId(tx.id())).isEqualTo("EXPIRED");
	}

	@Test
	void aQueuedTransactionHasNoLinkYetSoNothingIsDone() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		payOnce(m);
		Paid queued = payOnce(m);
		Long id = transactionIdOf(queued.seeded());
		String ref = jdbc.queryForObject("select gateway_client_ref from transactions where id = ?", String.class, id);
		assertThat(statusOfId(id)).isEqualTo("QUEUED");
		Instant next = nextAttempt(id);
		List<String> events = eventRows(id);

		assertAnswer(notify(key, body(ref, 3)), true, "000");

		assertThat(eventRows(id)).isEqualTo(events);
		assertThat(nextAttempt(id)).isEqualTo(next);
		assertThat(statusOfId(id)).isEqualTo("QUEUED");
	}

	@Test
	void theNotificationPassesThroughTheBudgetNeverAroundIt() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.ok(APPROVED);
		setBucket(m, "0", t0);

		notify(key, body(tx.ref(), 3));
		runWorkerAt(t0);

		assertThat(PAYPHONE.saleRequests()).as("no token: no query").isEmpty();
		assertThat(statusOfId(tx.id())).isEqualTo("AWAITING_PAYMENT");
		assertThat(jdbc.queryForObject("select last_error from outbox_jobs where type = 'VERIFY' and aggregate_id = ?",
				String.class, tx.id())).isEqualTo("Status query budget: token reserved");
		assertThat(nextAttempt(tx.id())).as("promised a token later").isAfter(t0);

		runWorkerAt(nextAttempt(tx.id()));
		assertThat(PAYPHONE.saleRequests()).hasSize(1);
		assertThat(statusOfId(tx.id())).isEqualTo("APPROVED");
	}

	// ---- the generic hint service ----

	@Test
	void aJobWaitingForAPromisedTokenIsLeftAlone() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		jdbc.update("update outbox_jobs set last_error = 'Status query budget: token reserved', next_attempt_at = ? "
				+ "where type = 'VERIFY' and aggregate_id = ?", Timestamp.from(t0.plusSeconds(20)), tx.id());
		sync();

		ProviderHints.Outcome outcome = hints.notified(m.tenantGateway(), tx.ref(), "3");

		assertThat(outcome).isEqualTo(ProviderHints.Outcome.NOT_SCHEDULED);
		assertThat(nextAttempt(tx.id())).as("the promise is kept: no token is bypassed").isEqualTo(t0.plusSeconds(20));
		assertThat(notifiedEvents(tx.id())).isZero();
	}

	@Test
	void aJobThatIsRunningRightNowIsLeftAlone() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		jdbc.update("update outbox_jobs set status = 'PROCESSING', locked_at = ? where type = 'VERIFY' and aggregate_id = ?",
				Timestamp.from(clock.instant()), tx.id());
		sync();

		assertThat(hints.notified(m.tenantGateway(), tx.ref(), "3")).isEqualTo(ProviderHints.Outcome.NOT_SCHEDULED);
		assertThat(notifiedEvents(tx.id())).isZero();
	}

	@Test
	void aMissingVerifyJobIsCreatedOnceWithItsDeadline() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		jdbc.update("delete from outbox_jobs where type = 'VERIFY' and aggregate_id = ?", tx.id());
		sync();

		assertThat(hints.notified(m.tenantGateway(), tx.ref(), "3")).isEqualTo(ProviderHints.Outcome.SCHEDULED);

		assertThat(jobCount("VERIFY", tx.id())).isEqualTo(1);
		assertThat(nextAttempt(tx.id())).isEqualTo(t0);
		assertThat(instantOf("select deadline_at from outbox_jobs where type = 'VERIFY' and aggregate_id = ?", tx.id()))
				.isAfter(t0.plus(Duration.ofHours(1)));
		assertThat(notifiedEvents(tx.id())).isEqualTo(1);
	}

	@Test
	void theServiceReportsWhatItDid() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);

		assertThat(hints.notified(m.tenantGateway(), "NOSUCHREF00001", "3")).isEqualTo(ProviderHints.Outcome.UNKNOWN_TRANSACTION);
		assertThat(hints.notified(m.tenantGateway(), tx.ref(), "3")).isEqualTo(ProviderHints.Outcome.SCHEDULED);
		assertThat(hints.notified(m.tenantGateway(), tx.ref(), "3")).isEqualTo(ProviderHints.Outcome.THROTTLED);
		jdbc.update("update transactions set status = 'APPROVED' where id = ?", tx.id());
		sync();
		assertThat(hints.notified(m.tenantGateway(), tx.ref(), "3")).isEqualTo(ProviderHints.Outcome.NOT_AWAITING_PAYMENT);
	}

	// ---- spoofing ----

	@Test
	void aThousandSpoofedNotificationsCauseAtMostOneConfirmingQueryPerThrottleWindow() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.ok(PENDING);
		PAYPHONE.requests.clear();
		String forged = body(tx.ref(), 3);

		for (int i = 0; i < 1000; i++) {
			assertThat(notify(key, forged).raw()).isEqualTo(OK);
		}
		assertThat(PAYPHONE.requests).as("the requests themselves query nothing").isEmpty();
		runWorkerAt(t0);
		for (int i = 0; i < 1000; i++) {
			notify(key, forged);
		}
		runWorkerAt(t0);

		assertThat(PAYPHONE.saleRequests()).as("window 1: one confirming query for 2000 notifications").hasSize(1);
		assertThat(notifiedEvents(tx.id())).as("bounded events: one per window").isEqualTo(1);
		assertThat(jobCount("VERIFY", tx.id())).isEqualTo(1);
		assertThat(statusOfId(tx.id())).isEqualTo("AWAITING_PAYMENT");

		Instant t1 = t0.plusSeconds(4);
		clock.set(t1);
		for (int i = 0; i < 1000; i++) {
			notify(key, forged);
		}
		runWorkerAt(t1);

		assertThat(PAYPHONE.saleRequests()).as("window 2: one more query").hasSize(2);
		assertThat(notifiedEvents(tx.id())).isEqualTo(2);
		assertThat(jobCount("VERIFY", tx.id())).isEqualTo(1);
		assertThat(statusOfId(tx.id())).as("a forged notification still approves nothing").isEqualTo("AWAITING_PAYMENT");
		assertThat(eventTypes(tx.id())).doesNotContain("APPROVED");
	}

	// ---- isolation ----

	@Test
	void aKeyOfOneTenantNeverTouchesAnotherTenantsTransaction() throws Exception {
		String keyA = newKey();
		String keyB = newKey();
		Merchant a = payphone(keyA);
		Merchant b = payphone(keyB);
		Instant t0 = clock.instant();
		Tx txA = pay(a);
		Tx txB = pay(b);
		List<String> eventsB = eventRows(txB.id());

		// B's reference through A's key: unknown to A, so success and nothing happens to B.
		assertAnswer(notify(keyA, body(txB.ref(), 3)), true, "000");
		assertThat(eventRows(txB.id())).isEqualTo(eventsB);
		assertThat(nextAttempt(txB.id())).isEqualTo(t0.plusSeconds(5));

		// A's reference through B's key: same.
		List<String> eventsA = eventRows(txA.id());
		assertAnswer(notify(keyB, body(txA.ref(), 3)), true, "000");
		assertThat(eventRows(txA.id())).isEqualTo(eventsA);
		assertThat(nextAttempt(txA.id())).isEqualTo(t0.plusSeconds(5));

		// Each key does reach its own transaction.
		notify(keyA, body(txA.ref(), 3));
		assertThat(notifiedEvents(txA.id())).isEqualTo(1);
		assertThat(notifiedEvents(txB.id())).isZero();
	}

	@Test
	void rotatingTheKeyKillsTheOldOneAtOnce() throws Exception {
		String oldKey = newKey();
		Merchant m = payphone(oldKey);
		Tx tx = pay(m);
		assertAnswer(notify(oldKey, body(tx.ref(), 3)), true, "000");

		String newKey = newKey();
		TenantGateway tg = tenantGateways.findById(m.tenantGateway().getId()).orElseThrow();
		tg.rotateNotificationKey(newKey);
		tenantGateways.saveAndFlush(tg);

		assertAnswer(notify(oldKey, body(tx.ref(), 3)), false, "666");
		assertAnswer(notify(newKey, body(tx.ref(), 3)), true, "000");
	}

	// ---- personal data ----

	@Test
	void thePayloadsPersonalDataIsNeverStoredLoggedOrAnswered() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Instant t0 = clock.instant();
		Tx tx = pay(m);
		PAYPHONE.sale = r -> Reply.ok(APPROVED);
		List<String> everything = new ArrayList<>();

		Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
		Level before = root.getLevel();
		ListAppender<ILoggingEvent> all = new ListAppender<>();
		all.start();
		root.addAppender(all);
		root.setLevel(Level.TRACE);
		try {
			Answer a = notify(key, realisticPayload(tx.ref(), STORE));
			everything.add(a.raw());
			Answer unknown = notify(key, realisticPayload("NOSUCHREF00001", STORE));
			everything.add(unknown.raw());
			Answer malformed = notify(key, "{\"Email\":\"buyer." + PII + "@pii-example.test\",\"Phone\":");
			everything.add(malformed.raw());
			Answer missing = notify(key, "{\"Email\":\"buyer." + PII + "@pii-example.test\"}");
			everything.add(missing.raw());
			runWorkerAt(t0);
		}
		finally {
			root.detachAppender(all);
			root.setLevel(before);
		}
		assertThat(statusOfId(tx.id())).isEqualTo("APPROVED");

		for (ILoggingEvent e : List.copyOf(all.list)) {
			everything.add(e.getFormattedMessage());
			everything.add(String.valueOf(e.getMessage()));
			if (e.getArgumentArray() != null) {
				everything.add(java.util.Arrays.toString(e.getArgumentArray()));
			}
			if (e.getThrowableProxy() != null) {
				everything.add(ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(e.getThrowableProxy()));
			}
		}
		assertThat(all.list).as("the log capture saw the application work").isNotEmpty();
		sync();
		for (String table : jdbc.queryForList("select table_name from information_schema.tables "
				+ "where lower(table_schema) = 'public' and table_type = 'BASE TABLE'", String.class)) {
			for (var row : jdbc.queryForList("select * from " + table)) {
				everything.add(table + ": " + row);
			}
		}

		String text = String.join("\n", everything);
		assertThat(text).as("a table, log line or answer held personal data").doesNotContain(PII)
				.doesNotContain("pii-example.test").doesNotContain("98765432").doesNotContain("1710034065")
				.doesNotContain("411111");
		assertThat(text).as("the payload's store id and the tenant token stay out too").doesNotContain(STORE)
				.doesNotContain(TOKEN);
		assertThat(jdbc.queryForList("select coalesce(last_error, '') from outbox_jobs", String.class))
				.noneMatch(s -> s.contains(PII));
		assertThat(jdbc.queryForObject("select payload is null from outbox_jobs where type = 'VERIFY' and aggregate_id = ?",
				Boolean.class, tx.id())).as("the job carries no payload at all").isTrue();
		assertThat(TransactionStatus.valueOf(statusOfId(tx.id()))).isEqualTo(TransactionStatus.APPROVED);
	}

	// ---- the path is public ----

	@Test
	void theEndpointNeedsNoCredentialsAndIgnoresAnyAuthenticationHeader() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		var headers = new org.springframework.http.HttpHeaders();

		assertAnswer(notify(key, body(tx.ref(), 3), headers), true, "000");

		headers.set("Authorization", "Bearer garbage.garbage.garbage");
		headers.set("X-API-Key", "kod_garbage");
		headers.set("X-Checkout-Token", "chk_garbage");
		headers.set("X-Public-Key", "kod_pk_garbage");
		headers.set("Origin", "https://evil.example");
		assertAnswer(notify(key, body(tx.ref(), 3), headers), true, "000");
		assertAnswer(notify(newKey(), body(tx.ref(), 3), headers), false, "666");
	}

	@Test
	void lookAlikePathsAreNotTheEndpointAndTheProtectedPrefixesStayProtected() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);
		String body = body(tx.ref(), 3);

		for (String path : List.of("/api/v1/webhooks/payphone/" + key + "/notificacionpago",
				"/api/v1/webhooks/payphone/" + key + "/NotificacionPago/",
				"/api/v1/webhooks/payphone/" + key + "/NotificacionPago/extra",
				"/api/v1/webhooks/payphone/" + key,
				"/api/v1/webhooksx/payphone/" + key + "/NotificacionPago",
				"/API/V1/WEBHOOKS/payphone/" + key + "/NotificacionPago",
				"/api/v1/webhooks/other/" + key + "/NotificacionPago")) {
			int status = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn()
					.getResponse().getStatus();
			assertThat(status).as(path + " is neither the endpoint nor an authentication challenge").isEqualTo(404);
		}
		assertThat(notifiedEvents(tx.id())).as("none of them reached the handler").isZero();

		// A path that climbs out of the public prefix into the admin API is still an admin path: 401, not a pass-through.
		int climbed = mvc.perform(post("/api/v1/webhooks/payphone/../../tenants/x/gateways/y/notification-key")
				.contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse().getStatus();
		assertThat(climbed).isEqualTo(401);
		int admin = mvc.perform(post("/api/v1/tenants/x/gateways/y/notification-key")).andReturn().getResponse().getStatus();
		assertThat(admin).isEqualTo(401);
	}

	@Test
	void theVerifyJobMarkerIsTheFixedReasonOnly() throws Exception {
		String key = newKey();
		Merchant m = payphone(key);
		Tx tx = pay(m);

		notify(key, realisticPayload(tx.ref(), STORE));

		assertThat(jdbc.queryForObject("select last_error from outbox_jobs where type = 'VERIFY' and aggregate_id = ?",
				String.class, tx.id())).isEqualTo(PaymentVerifyJobHandler.NOTIFIED_REASON);
	}
}
