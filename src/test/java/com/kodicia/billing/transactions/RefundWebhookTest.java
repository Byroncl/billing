package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.RefundSettlement;
import com.kodicia.billing.transactions.webhook.WebhookRequest;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import com.kodicia.billing.transactions.webhook.WebhookSigner;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The refund webhooks (T35a): {@code refund.completed} and {@code refund.failed}, enqueued by the settlement in its own database
 * transaction as a REFUND_WEBHOOK job (the refund is the aggregate, so a refund never competes with the transaction's own WEBHOOK
 * job for the unique (type, aggregate) key), delivered through the SAME signing, SSRF guard and headers as the transaction
 * webhooks. The delivery log of the transaction webhooks cannot hold refund events (its event type is limited to transaction.*
 * and it references a transaction), so refund deliveries are NOT logged there: they have their own log (V32, see
 * RefundWebhookDeliveryLogTest).
 */
public class RefundWebhookTest extends RefundTestSupport {

	static final String SECRET = "whsec_refund_test_secret_value";
	static final String URL = "https://hooks.example.com/in/very-private-token?k=also-private";
	static final String TYPE = "REFUND_WEBHOOK";

	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;
	@Autowired
	OutboxJobRepository outboxJobs;
	@Autowired
	RefundSettlement settlement;

	private final ObjectMapper json = new ObjectMapper();

	@BeforeEach
	void resetFakes() {
		resolver.reset();
		sender.reset();
	}

	private Merchant configured() {
		Merchant m = payphoneMerchant();
		webhookSettings(m, URL, SECRET);
		return m;
	}

	private Refund fullRefund(Merchant m, Transaction t) {
		return refunds.create(request(m, t, null)).refund();
	}

	private OutboxJob webhookJob(Refund r) {
		List<OutboxJob> found = outboxJobs.findAll().stream()
				.filter(j -> TYPE.equals(j.getType()) && j.getAggregateId().equals(r.getId())).toList();
		assertThat(found).hasSize(1);
		return found.get(0);
	}

	private JsonNode bodyOf(WebhookRequest request) throws Exception {
		return json.readTree(new String(request.body(), StandardCharsets.UTF_8));
	}

	private static List<String> fieldNames(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	// ---------------- enqueued once, only for a final refund, in the settlement's transaction ----------------

	@Test
	void noWebhookExistsWhileTheRefundIsNotFinal() {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);

		assertThat(jobCount(TYPE, refund.getId())).isZero();
		assertThat(settlement.markProcessing(refund.getId())).isTrue();
		assertThat(jobCount(TYPE, refund.getId())).isZero();
	}

	@Test
	void aCompletionEnqueuesExactlyOneWebhookJobWithOnlyTheEventIdentityAndAnotherSettlementAddsNone() {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		settlement.markProcessing(refund.getId());

		assertThat(settlement.complete(refund.getId())).isTrue();
		assertThat(settlement.complete(refund.getId())).isFalse();
		assertThat(settlement.fail(refund.getId(), com.kodicia.billing.transactions.domain.RefundFailureCode.PROVIDER_REJECTED,
				com.kodicia.billing.transactions.domain.Source.WORKER)).isFalse();

		OutboxJob job = webhookJob(refund);
		assertThat(job.getPayload().keySet()).containsExactlyInAnyOrder("eventId", "type", "createdAt");
		assertThat(job.getPayload()).containsEntry("type", "refund.completed");
	}

	@Test
	void aFailureEnqueuesTheFailedEvent() {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);

		settlement.fail(refund.getId(), com.kodicia.billing.transactions.domain.RefundFailureCode.WINDOW_CLOSED,
				com.kodicia.billing.transactions.domain.Source.SYSTEM);

		assertThat(webhookJob(refund).getPayload()).containsEntry("type", "refund.failed");
	}

	// ---------------- the delivery ----------------

	@Test
	void theCompletedWebhookIsSignedHasOnlyTheFixedFieldsAndTheStableEventId() throws Exception {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);

		drain();

		assertThat(sender.requests).hasSize(1);
		WebhookRequest request = sender.requests.get(0);
		assertThat(request.target().host()).isEqualTo("hooks.example.com");
		assertThat(request.address()).isEqualTo(FakeHostResolver.PUBLIC);
		JsonNode event = bodyOf(request);
		assertThat(fieldNames(event)).containsExactlyInAnyOrder("id", "type", "createdAt", "data");
		assertThat(event.get("type").asString()).isEqualTo("refund.completed");
		assertThat(request.headers()).containsEntry("Kodicia-Event-Id", event.get("id").asString());
		assertThat(request.headers().keySet()).containsExactlyInAnyOrder("Content-Type", "User-Agent", "Kodicia-Event-Id",
				"Kodicia-Signature");
		assertThat(WebhookSigner.verify(SECRET, request.headers().get("Kodicia-Signature"), request.body())).isTrue();
		JsonNode data = event.get("data");
		assertThat(fieldNames(data)).containsExactlyInAnyOrder("refundId", "transactionId", "amount", "currency", "status",
				"failureCode");
		assertThat(data.get("refundId").asString()).isEqualTo(refund.getPublicId().toString());
		assertThat(data.get("transactionId").asString()).isEqualTo(t.getPublicId().toString());
		assertThat(data.get("amount").asString()).isEqualTo("25.00");
		assertThat(data.get("currency").asString()).isEqualTo("USD");
		assertThat(data.get("status").asString()).isEqualTo("COMPLETED");
		assertThat(data.get("failureCode").isNull()).isTrue();
		String raw = new String(request.body(), StandardCharsets.UTF_8);
		assertThat(raw).doesNotContain(SECRET).doesNotContain("hooks.example.com").doesNotContain(TOKEN)
				.doesNotContain(STORE).doesNotContain("tenant").doesNotContain("requestedBy")
				.doesNotContain("\"gatewayReference\"").doesNotContain("\"metadata\"");
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("DONE");
		assertThat(capturedLogs()).doesNotContain(SECRET).doesNotContain("very-private-token");
	}

	@Test
	void theFailedWebhookCarriesTheFixedFailureCode() throws Exception {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		PAYPHONE.reverse = r -> new Reply(400, "{\"message\":\"provider words\",\"errorCode\":20}");

		drain();

		assertThat(sender.requests).hasSize(1);
		JsonNode event = bodyOf(sender.requests.get(0));
		assertThat(event.get("type").asString()).isEqualTo("refund.failed");
		assertThat(event.get("data").get("status").asString()).isEqualTo("FAILED");
		assertThat(event.get("data").get("failureCode").asString()).isEqualTo("PROVIDER_REJECTED");
		assertThat(new String(sender.requests.get(0).body(), StandardCharsets.UTF_8)).doesNotContain("provider words");
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("DONE");
	}

	@Test
	void aFailedAttemptIsRetriedWithTheSameEventId() throws Exception {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		sender.behaviour = r -> WebhookSendResult.response(503);

		drain();
		assertThat(sender.requests).hasSize(1);
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("PENDING");
		assertThat(sender.requests.get(0).headers()).doesNotContainKey("Kodicia-Redelivery");
		sender.behaviour = r -> WebhookSendResult.response(200);
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = ? and aggregate_id = ?",
				Timestamp.from(clock.instant().minusSeconds(1)), TYPE, refund.getId());
		drain();

		assertThat(sender.requests).hasSize(2);
		// The Kodicia-Redelivery hint follows the delivery log, which needs real commits: RefundWebhookDeliveryLogTest covers it.
		assertThat(sender.requests.get(1).headers().get("Kodicia-Event-Id"))
				.isEqualTo(sender.requests.get(0).headers().get("Kodicia-Event-Id"));
		assertThat(WebhookSigner.verify(SECRET, sender.requests.get(1).headers().get("Kodicia-Signature"),
				sender.requests.get(1).body())).isTrue();
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("DONE");
	}

	@Test
	void aBlockedAddressIsNeverSentToAndIsRetriedLikeATransactionWebhook() {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("127.0.0.1"));

		drain();

		assertThat(sender.requests).isEmpty();
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("PENDING");
		assertThat(jdbc.queryForObject("select last_error from outbox_jobs where type = ? and aggregate_id = ?", String.class,
				TYPE, refund.getId())).isEqualTo("BLOCKED_ADDRESS");
	}

	@Test
	void withoutAUrlOrASecretTheJobIsSkippedAndNothingIsSent() {
		Merchant noUrl = payphoneMerchant();
		Refund first = fullRefund(noUrl, approved(noUrl, "25.00"));
		Merchant noSecret = payphoneMerchant();
		webhookSettings(noSecret, URL, null);
		Refund second = fullRefund(noSecret, approved(noSecret, "25.00"));

		drain();

		assertThat(sender.requests).isEmpty();
		assertThat(jobStatus(TYPE, first.getId())).isEqualTo("SKIPPED");
		assertThat(jobStatus(TYPE, second.getId())).isEqualTo("SKIPPED");
	}

	@Test
	void refundDeliveriesAreNotWrittenToTheTransactionDeliveryLog() {
		Merchant m = configured();
		Transaction t = approved(m, "25.00");
		fullRefund(m, t);

		drain();

		assertThat(sender.requests).hasSize(1);
		assertThat(jdbc.queryForObject("select count(*) from webhook_deliveries", Long.class)).isZero();
	}
}
