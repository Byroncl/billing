package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.webhook.DeliveryOutcome;
import com.kodicia.billing.transactions.webhook.RefundDeliveryAttempt;
import com.kodicia.billing.transactions.webhook.RefundWebhookDelivery;
import com.kodicia.billing.transactions.webhook.RefundWebhookDeliveryLogService;
import com.kodicia.billing.transactions.webhook.RefundWebhookDeliveryRepository;
import com.kodicia.billing.transactions.webhook.WebhookDeliveryCleanup;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The refund webhook delivery log (V32): one row per attempt written by the REFUND_WEBHOOK handler, with the same closed
 * outcomes as the transaction log, attempt numbers that continue across retries and redeliveries, the {@code Kodicia-Redelivery}
 * hint driven by the log, a log that can never fail a delivery, the cascade with the refund and the shared retention.
 */
public class RefundWebhookDeliveryLogTest extends RefundWebhookCommittedSupport {

	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;
	@Autowired
	RefundWebhookDeliveryRepository deliveries;
	@Autowired
	WebhookDeliveryCleanup cleanup;
	@Autowired
	PlatformTransactionManager transactionManager;

	@BeforeEach
	void resetFakes() {
		resolver.reset();
		sender.reset();
	}

	private Refund completedRefund(Merchant m) {
		return refundOf(m);
	}

	private List<Map<String, Object>> rows(Refund r) {
		return jdbc.queryForList("select attempt_no, outcome, http_status, event_type from refund_webhook_deliveries "
				+ "where refund_id = ? order by attempt_no", r.getId());
	}

	private void makeDue(Refund r) {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = ? and aggregate_id = ?",
				Timestamp.from(clock.instant().minusSeconds(1)), TYPE, r.getId());
	}

	@Test
	void aSuccessfulDeliveryLogsOneOkRowWithTheStatusAndTheEventType() {
		Refund refund = completedRefund(configured());

		drain();

		assertThat(rows(refund)).hasSize(1);
		Map<String, Object> row = rows(refund).get(0);
		assertThat(row).containsEntry("outcome", "OK").containsEntry("event_type", "refund.completed");
		assertThat(((Number) row.get("attempt_no")).intValue()).isEqualTo(1);
		assertThat(((Number) row.get("http_status")).intValue()).isEqualTo(200);
		String eventId = jdbc.queryForObject("select cast(event_id as varchar) from refund_webhook_deliveries where refund_id = ?",
				String.class, refund.getId());
		assertThat(sender.requests.get(0).headers()).containsEntry("Kodicia-Event-Id", eventId);
	}

	@Test
	void everyOutcomeIsLoggedWithAFixedNameAndNothingElse() {
		Merchant m = configured();
		Refund http = completedRefund(m);
		sender.behaviour = r -> WebhookSendResult.response(503);
		drain();
		assertThat(rows(http)).extracting(r -> r.get("outcome")).containsExactly("HTTP_ERROR");
		assertThat(((Number) rows(http).get(0).get("http_status")).intValue()).isEqualTo(503);

		sender.reset();
		sender.behaviour = r -> WebhookSendResult.timeout();
		Refund timeout = completedRefund(configured());
		drain();
		assertThat(rows(timeout)).extracting(r -> r.get("outcome")).containsExactly("TIMEOUT");
		assertThat(rows(timeout).get(0).get("http_status")).isNull();

		sender.reset();
		sender.behaviour = r -> WebhookSendResult.connectionError();
		Refund connection = completedRefund(configured());
		drain();
		assertThat(rows(connection)).extracting(r -> r.get("outcome")).containsExactly("CONNECTION_ERROR");

		sender.reset();
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("127.0.0.1"));
		Refund blocked = completedRefund(configured());
		drain();
		assertThat(rows(blocked)).extracting(r -> r.get("outcome")).containsExactly("BLOCKED_ADDRESS");
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void withoutAUrlOrASecretTheSkipIsLoggedAndNothingIsSent() {
		Refund first = completedRefund(unconfigured());
		Merchant noSecret = unconfigured();
		webhookSettings(noSecret, URL, null);
		Refund second = completedRefund(noSecret);

		drain();

		assertThat(rows(first)).extracting(r -> r.get("outcome")).containsExactly("SKIPPED_NO_URL");
		assertThat(rows(second)).extracting(r -> r.get("outcome")).containsExactly("SKIPPED_NO_SECRET");
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void aRetryContinuesTheAttemptNumbersAndSendsTheRedeliveryHintFromTheSecondAttempt() {
		Refund refund = completedRefund(configured());
		sender.behaviour = r -> WebhookSendResult.response(503);
		drain();
		sender.behaviour = r -> WebhookSendResult.response(200);
		makeDue(refund);
		drain();

		assertThat(rows(refund)).extracting(r -> r.get("outcome")).containsExactly("HTTP_ERROR", "OK");
		assertThat(rows(refund)).extracting(r -> ((Number) r.get("attempt_no")).intValue()).containsExactly(1, 2);
		assertThat(sender.requests.get(0).headers()).doesNotContainKey("Kodicia-Redelivery");
		assertThat(sender.requests.get(1).headers()).containsEntry("Kodicia-Redelivery", "true");
		assertThat(jdbc.queryForObject("select count(distinct event_id) from refund_webhook_deliveries where refund_id = ?",
				Integer.class, refund.getId())).isEqualTo(1);
	}

	@Test
	void aRedeliveryAfterAResetJobStillCarriesTheHintBecauseTheLogRemembersTheFirstAttempt() {
		Refund refund = completedRefund(configured());
		drain();
		assertThat(sender.requests.get(0).headers()).doesNotContainKey("Kodicia-Redelivery");
		// what an accepted redelivery does to the job: attempts back to 0 and due now
		jdbc.update("update outbox_jobs set status = 'PENDING', attempts = 0, next_attempt_at = ? where type = ? and aggregate_id = ?",
				Timestamp.from(clock.instant().minusSeconds(1)), TYPE, refund.getId());
		drain();

		assertThat(sender.requests).hasSize(2);
		assertThat(sender.requests.get(1).headers()).containsEntry("Kodicia-Redelivery", "true");
		assertThat(rows(refund)).extracting(r -> ((Number) r.get("attempt_no")).intValue()).containsExactly(1, 2);
	}

	@Test
	void theLogHoldsNoUrlHeaderBodySignatureOrSecret() {
		Refund refund = completedRefund(configured());
		drain();

		assertThat(jdbc.queryForList("select column_name from information_schema.columns where "
				+ "table_name = 'refund_webhook_deliveries'", String.class).stream().map(String::toLowerCase).toList())
				.containsExactlyInAnyOrder("id", "refund_id", "event_id", "event_type", "attempt_no", "outcome", "http_status",
						"duration_ms", "occurred_at");
		assertThat(jdbc.queryForList("select * from refund_webhook_deliveries where refund_id = ?", refund.getId()).toString())
				.doesNotContain(SECRET).doesNotContain("hooks.example.com").doesNotContain("very-private-token");
		assertThat(capturedLogs()).doesNotContain(SECRET).doesNotContain("very-private-token");
	}

	@Test
	void theRefundDeliveriesAndTheTransactionDeliveriesStayInTheirOwnTables() {
		Merchant m = configured();
		Refund refund = refundOf(m);
		drain();

		assertThat(rows(refund)).hasSize(1);
		assertThat(jdbc.queryForObject("select count(*) from webhook_deliveries", Long.class)).isZero();
	}

	@Test
	void aLogThatCannotWriteNeverBreaksTheCaller() {
		RefundWebhookDeliveryRepository broken = mock(RefundWebhookDeliveryRepository.class);
		when(broken.lastAttemptNo(any())).thenThrow(new IllegalStateException("db down " + URL));
		when(broken.existsByRefundId(any())).thenThrow(new IllegalStateException("db down " + URL));
		RefundWebhookDeliveryLogService service = new RefundWebhookDeliveryLogService(broken, transactionManager);

		service.record(new RefundDeliveryAttempt(1L, UUID.randomUUID(), "refund.completed", DeliveryOutcome.OK, 200, 5,
				Instant.now()));

		assertThat(service.hasPreviousAttempt(1L)).isFalse();
		assertThat(capturedLogs()).doesNotContain("hooks.example.com").doesNotContain("very-private-token");
	}

	@Test
	void theRowsGoWithTheirRefund() {
		Refund refund = completedRefund(configured());
		drain();
		assertThat(rows(refund)).hasSize(1);

		jdbc.update("delete from outbox_jobs where type in ('REFUND', ?) and aggregate_id = ?", TYPE, refund.getId());
		jdbc.update("delete from refunds where id = ?", refund.getId());
		assertThat(jdbc.queryForObject("select count(*) from refund_webhook_deliveries where refund_id = ?", Long.class,
				refund.getId())).isZero();
	}

	@Test
	void theSharedCleanupDeletesOnlyTheRefundRowsOlderThanTheRetention() {
		Refund refund = completedRefund(configured());
		Instant now = clock.instant();
		UUID event = UUID.randomUUID();
		deliveries.saveAndFlush(RefundWebhookDelivery.create(refund.getId(), event, "refund.completed", 1, DeliveryOutcome.OK,
				200, 5, now.minus(Duration.ofDays(120))));
		deliveries.saveAndFlush(RefundWebhookDelivery.create(refund.getId(), event, "refund.completed", 2, DeliveryOutcome.OK,
				200, 5, now.minus(Duration.ofDays(89))));
		deliveries.saveAndFlush(RefundWebhookDelivery.create(refund.getId(), event, "refund.completed", 3, DeliveryOutcome.OK,
				200, 5, now.minusSeconds(60)));

		assertThat(cleanup.deleteExpired()).isEqualTo(1);

		assertThat(rows(refund)).extracting(r -> ((Number) r.get("attempt_no")).intValue()).containsExactly(2, 3);
		assertThat(cleanup.deleteExpired()).isZero();
	}
}
