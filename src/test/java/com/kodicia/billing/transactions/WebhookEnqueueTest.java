package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.webhook.WebhookProperties;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A WEBHOOK job is queued with the final status (rollback atomicity: WebhookCommittedFlowTest). */
public class WebhookEnqueueTest extends TransactionsTestSupport {

	@Autowired
	PaymentService payments;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	WebhookProperties webhookProperties;

	private Transaction pending(Merchant m) {
		return seedTransaction(m, "ext-1", "15.00", TransactionStatus.PENDING, Instant.now());
	}

	private OutboxJob webhook(Transaction t) {
		return jobs.findByTypeAndAggregateId("WEBHOOK", t.getId()).orElseThrow();
	}

	@Test
	void approvedDeclinedAndFailedEachQueueOneWebhookWithTheMatchingEvent() {
		Merchant m = merchantWithAdapter();
		Transaction approved = pending(m);
		Transaction declined = pending(m);
		Transaction failed = pending(m);

		payments.applyResult(approved.getId(), ChargeResult.approved("a-1"));
		payments.applyResult(declined.getId(), ChargeResult.declined("d-1"));
		payments.applyResult(failed.getId(), ChargeResult.failed(null));

		assertThat(webhook(approved).getPayload()).containsEntry("type", "transaction.approved");
		assertThat(webhook(declined).getPayload()).containsEntry("type", "transaction.declined");
		assertThat(webhook(failed).getPayload()).containsEntry("type", "transaction.failed");
		assertThat(jobs.findAll().stream().filter(j -> j.getType().equals("WEBHOOK"))).hasSize(3);
	}

	@Test
	void failIfPendingAfterExhaustionQueuesTransactionFailed() {
		Transaction t = pending(merchantWithAdapter());
		payments.failIfPending(t.getId());
		assertThat(webhook(t).getPayload()).containsEntry("type", "transaction.failed");
	}

	@Test
	void theJobIsPendingUsesWebhookMaxAttemptsAndCarriesOnlyNonSensitivePayload() {
		Transaction t = pending(merchantWithAdapter());
		payments.applyResult(t.getId(), ChargeResult.approved("gw-secret-ref"));

		OutboxJob job = webhook(t);
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).isZero();
		assertThat(job.getMaxAttempts()).isEqualTo(webhookProperties.maxAttempts()).isEqualTo(8);
		assertThat(job.getPayload()).containsOnlyKeys("eventId", "type", "createdAt");
		assertThat(UUID.fromString((String) job.getPayload().get("eventId"))).isNotNull();
		assertThat(Instant.parse((String) job.getPayload().get("createdAt"))).isNotNull();
		assertThat(job.getPayload().toString()).doesNotContain("gw-secret-ref").doesNotContain("ext-1")
				.doesNotContain(t.getPublicId().toString());
	}

	@Test
	void settlingTwiceNeverQueuesASecondWebhook() {
		Transaction t = pending(merchantWithAdapter());
		assertThat(payments.applyResult(t.getId(), ChargeResult.approved("a-1"))).isTrue();
		assertThat(payments.applyResult(t.getId(), ChargeResult.declined("d-1"))).isFalse();
		payments.failIfPending(t.getId());

		assertThat(jobs.findAll().stream().filter(j -> j.getType().equals("WEBHOOK"))).hasSize(1);
		assertThat(webhook(t).getPayload()).containsEntry("type", "transaction.approved");
	}

	@Test
	void openingAPaymentQueuesTheChargeButNoWebhookBecauseThePendingStatusEmitsNothing() {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		Transaction t = payments.open(s.session().getId()).transaction();

		assertThat(jobs.findByTypeAndAggregateId("CHARGE", t.getId())).isPresent();
		assertThat(jobs.findByTypeAndAggregateId("WEBHOOK", t.getId())).isEmpty();
	}

	@Test
	void twoTransactionsGetDistinctStableEventIds() {
		Merchant m = merchantWithAdapter();
		Transaction a = pending(m);
		Transaction b = pending(m);
		payments.applyResult(a.getId(), ChargeResult.approved("a"));
		payments.applyResult(b.getId(), ChargeResult.approved("b"));
		assertThat(webhook(a).getPayload().get("eventId")).isNotEqualTo(webhook(b).getPayload().get("eventId"));
	}

	@Test
	void settingsAndStatusLeftUntouchedWhenNoOneConfiguredWebhooks() {
		Merchant m = merchantWithAdapter();
		Transaction t = pending(m);
		payments.applyResult(t.getId(), ChargeResult.approved("a"));
		assertThat(settingsRepository.findByTenantId(m.tenant().getId())).as("enqueue never creates settings")
				.isEmpty();
		assertThat(transactions.findById(t.getId()).orElseThrow().getStatus()).isEqualTo(TransactionStatus.APPROVED);
	}

	@Test
	void webhookPropertiesHaveTheDocumentedDefaults() {
		WebhookProperties d = WebhookProperties.defaults();
		assertThat(d.maxAttempts()).isEqualTo(8);
		assertThat(d.allowPrivateAddresses()).isFalse();
		assertThat(d.connectTimeout()).isEqualTo(java.time.Duration.ofSeconds(3));
		assertThat(d.requestTimeout()).isEqualTo(java.time.Duration.ofSeconds(5));
		assertThat(webhookProperties.allowPrivateAddresses()).as("never enabled in tests").isFalse();
	}
}
