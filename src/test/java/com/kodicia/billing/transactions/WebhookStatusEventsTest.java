package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.webhook.WebhookEvent;
import com.kodicia.billing.transactions.webhook.WebhookJobHandler;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/**
 * Webhooks of the finer status model: one {@code transaction.<status>} event per FINAL status (now including canceled and
 * expired), exactly once, with the new status in the payload, and nothing for the in-flight states.
 */
public class WebhookStatusEventsTest extends TransactionsTestSupport {

	static final String SECRET = "whsec_status_events_secret";
	static final String URL = "https://hooks.example.com/in/status-events";

	@Autowired
	PaymentService payments;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	WebhookJobHandler handler;
	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;

	private final JsonMapper json = JsonMapper.builder().build();

	@BeforeEach
	void reset() {
		resolver.reset();
		sender.reset();
	}

	private Transaction inFlight(Merchant m, TransactionStatus status) {
		return seedTransaction(m, "order-" + status, "10.50", status, Instant.now());
	}

	private List<OutboxJob> webhooks(Transaction t) {
		return jobs.findAll().stream().filter(j -> j.getType().equals("WEBHOOK") && j.getAggregateId().equals(t.getId()))
				.toList();
	}

	@Test
	void theWebhookTypesAreOnePerFinalStatus() {
		assertThat(WebhookEvent.TYPES).containsExactlyInAnyOrder("transaction.approved", "transaction.declined",
				"transaction.canceled", "transaction.expired", "transaction.failed");
		for (TransactionStatus status : TransactionStatus.FINAL) {
			assertThat(WebhookEvent.typeFor(status)).contains("transaction." + status.name().toLowerCase());
		}
		for (TransactionStatus status : TransactionStatus.IN_FLIGHT) {
			assertThat(WebhookEvent.typeFor(status)).as(status.name()).isEmpty();
		}
	}

	@Test
	void everyFinalStatusQueuesExactlyOneWebhookWithItsType() {
		Merchant m = merchantWithAdapter();
		Map<String, ChargeResult> byType = new LinkedHashMap<>();
		byType.put("transaction.approved", ChargeResult.approved("a"));
		byType.put("transaction.declined", ChargeResult.declined("d"));
		byType.put("transaction.canceled", ChargeResult.canceled("c"));
		byType.put("transaction.failed", ChargeResult.failed(null));
		byType.forEach((type, result) -> {
			Transaction t = inFlight(m, TransactionStatus.AWAITING_PAYMENT);
			assertThat(payments.applyResult(t.getId(), result)).isTrue();
			assertThat(webhooks(t)).singleElement().satisfies(j -> assertThat(j.getPayload()).containsEntry("type", type));
		});

		Transaction expired = inFlight(m, TransactionStatus.AWAITING_PAYMENT);
		assertThat(payments.expireIfInFlight(expired.getId(), Source.WORKER)).isTrue();
		assertThat(webhooks(expired)).singleElement()
				.satisfies(j -> assertThat(j.getPayload()).containsEntry("type", "transaction.expired"));
	}

	@Test
	void aSecondFinalApplicationNeverQueuesASecondWebhook() {
		Merchant m = merchantWithAdapter();
		Transaction t = inFlight(m, TransactionStatus.PENDING);
		assertThat(payments.applyResult(t.getId(), ChargeResult.canceled("c"))).isTrue();
		assertThat(payments.applyResult(t.getId(), ChargeResult.approved("a"))).isFalse();
		assertThat(payments.expireIfInFlight(t.getId(), Source.WORKER)).isFalse();
		assertThat(payments.failIfPending(t.getId())).isFalse();
		assertThat(webhooks(t)).hasSize(1);
		assertThat(webhooks(t).get(0).getPayload()).containsEntry("type", "transaction.canceled");
	}

	@Test
	void inFlightTransitionsEmitNothing() {
		Merchant m = merchantWithAdapter();
		Transaction t = inFlight(m, TransactionStatus.PENDING);
		assertThat(payments.recordLink(t.getId(), "https://pay.example/x", Instant.now().plusSeconds(60))).isTrue();
		assertThat(transactions.findById(t.getId()).orElseThrow().getStatus())
				.isEqualTo(TransactionStatus.AWAITING_PAYMENT);
		assertThat(webhooks(t)).isEmpty();
	}

	@Test
	void theDeliveredBodyCarriesTheNewStatusAndNoPaymentUrl() throws Exception {
		Merchant m = merchantWithAdapter();
		webhookSettings(m, URL, SECRET);
		for (TransactionStatus status : List.of(TransactionStatus.CANCELED, TransactionStatus.EXPIRED)) {
			Transaction t = inFlight(m, TransactionStatus.AWAITING_PAYMENT);
			t.recordLink("https://pay.example/secret-link", Instant.now().plusSeconds(60));
			transactions.saveAndFlush(t);
			if (status == TransactionStatus.CANCELED) {
				payments.applyResult(t.getId(), ChargeResult.canceled("c"));
			}
			else {
				payments.expireIfInFlight(t.getId(), Source.WORKER);
			}
			OutboxJob job = webhooks(t).get(0);

			assertThat(handler.handle(job).kind()).isEqualTo(JobOutcome.Kind.DONE);

			String raw = new String(sender.requests.get(sender.requests.size() - 1).body(),
					java.nio.charset.StandardCharsets.UTF_8);
			assertThat(json.readTree(raw).get("type").asString()).isEqualTo("transaction." + status.name().toLowerCase());
			assertThat(json.readTree(raw).get("data").get("status").asString()).isEqualTo(status.name());
			assertThat(raw).doesNotContain("secret-link").doesNotContain("pay.example");
		}
	}

	@Test
	void theHandlerSkipsAnEventWhoseTransactionIsStillInFlight() {
		Merchant m = merchantWithAdapter();
		webhookSettings(m, URL, SECRET);
		for (TransactionStatus status : TransactionStatus.IN_FLIGHT) {
			Transaction t = inFlight(m, status);
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("eventId", UUID.randomUUID().toString());
			payload.put("type", "transaction.approved");
			payload.put("createdAt", "2026-03-04T05:00:00Z");
			OutboxJob job = OutboxJob.create("WEBHOOK", t.getId(), payload, 8, Instant.now());
			assertThat(handler.handle(job).kind()).as(status.name()).isEqualTo(JobOutcome.Kind.SKIPPED);
		}
		assertThat(sender.requests).isEmpty();
		assertThat(Set.copyOf(TransactionStatus.IN_FLIGHT)).hasSize(3);
	}
}
