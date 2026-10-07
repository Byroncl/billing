package com.kodicia.billing.transactions;

import static com.kodicia.billing.transactions.EventAsserts.assertEvent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import com.kodicia.billing.transactions.service.PaymentService;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The history with REAL commits: a status can never change without its event in the SAME database transaction, and a
 * rolled-back change leaves neither the status, nor the event, nor the webhook job behind.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class TransactionHistoryCommittedFlowTest extends TransactionsTestSupport {

	@Autowired
	PaymentService payments;
	@Autowired
	OutboxWorker worker;
	@Autowired
	FakeGatewayAdapter adapter;
	@Autowired
	TransactionEventRepository events;
	@Autowired
	PlatformTransactionManager transactionManager;

	private Merchant merchant;

	@BeforeEach
	void setUp() {
		adapter.reset();
		merchant = merchantWithAdapter();
	}

	@AfterEach
	void cleanUp() {
		Long tenantId = merchant.tenant().getId();
		List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
				Long.class, tenantId);
		jdbc.update("delete from outbox_jobs");
		// The events go with their transaction (ON DELETE CASCADE): the API never deletes either.
		jdbc.update("delete from transactions where tenant_id = ?", tenantId);
		jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
		jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	private Transaction payAndReload() throws Exception {
		Seeded s = seedOpenSession(merchant, "15.00");
		mvc.perform(post("/api/v1/checkout/session/pay").headers(widgetHeaders(s.token()))).andExpect(status().isOk());
		return transactions.findAll().stream().filter(t -> t.getTenantId().equals(merchant.tenant().getId()))
				.findFirst().orElseThrow();
	}

	private long eventCount() {
		return jdbc.queryForObject("select count(*) from transaction_events", Long.class);
	}

	private long webhookCount() {
		return jdbc.queryForObject("select count(*) from outbox_jobs where type = 'WEBHOOK'", Long.class);
	}

	private Transaction reload(Transaction t) {
		return transactions.findById(t.getId()).orElseThrow();
	}

	@Test
	void payingCommitsTheTransactionAndItsCreatedEventTogether() throws Exception {
		Transaction t = payAndReload();

		List<TransactionEvent> timeline = events.findByTransactionIdOrderByOccurredAtAscIdAsc(t.getId());
		assertThat(timeline).hasSize(1);
		assertEvent(timeline.get(0), null, TransactionStatus.PENDING, EventType.CREATED, null, Source.WIDGET, null);
	}

	@Test
	void theChargeCommitsTheStatusTheEventAndTheWebhookJobTogether() throws Exception {
		Transaction t = payAndReload();

		worker.runOnce();

		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
		List<TransactionEvent> timeline = events.findByTransactionIdOrderByOccurredAtAscIdAsc(t.getId());
		assertThat(timeline).extracting(TransactionEvent::getEventType).containsExactly(EventType.CREATED,
				EventType.APPROVED);
		assertEvent(timeline.get(1), TransactionStatus.PENDING, TransactionStatus.APPROVED, EventType.APPROVED,
				ReasonCode.PROVIDER_APPROVED, Source.WORKER, null);
		assertThat(webhookCount()).isEqualTo(1);
	}

	@Test
	void aRolledBackTransitionLeavesNoStatusNoEventAndNoWebhook() throws Exception {
		Transaction t = payAndReload();
		long before = eventCount();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);

		assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
			assertThat(payments.applyResult(t.getId(), ChargeResult.approved("gw-1"))).isTrue();
			assertThat(jdbc.queryForObject("select count(*) from transaction_events where transaction_id = ?",
					Long.class, t.getId())).as("the event exists inside the open transaction").isEqualTo(before + 1);
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.PENDING);
		assertThat(eventCount()).isEqualTo(before);
		assertThat(webhookCount()).isZero();
	}

	@Test
	void everyKindOfTransitionRollsBackItsEvent() throws Exception {
		Transaction t = payAndReload();
		long before = eventCount();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);

		assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
			payments.recordLink(t.getId(), "https://pay.example/x", java.time.Instant.now().plusSeconds(60));
			payments.expireIfInFlight(t.getId(), Source.WORKER);
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		Transaction reloaded = reload(t);
		assertThat(reloaded.getStatus()).isEqualTo(TransactionStatus.PENDING);
		assertThat(reloaded.getPaymentUrl()).isNull();
		assertThat(eventCount()).isEqualTo(before);
	}

	@Test
	void aRolledBackCreationLeavesNeitherTheTransactionNorItsCreatedEvent() throws Exception {
		Seeded s = seedOpenSession(merchant, "15.00");
		long transactionsBefore = transactions.count();
		long before = eventCount();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);

		assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
			payments.open(s.session().getId());
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		assertThat(transactions.count()).isEqualTo(transactionsBefore);
		assertThat(eventCount()).isEqualTo(before);
	}

	@Test
	void anIdempotentNoOpAfterCommitWritesNothingMore() throws Exception {
		Transaction t = payAndReload();
		worker.runOnce();
		long before = eventCount();

		assertThat(payments.applyResult(t.getId(), ChargeResult.declined("late"))).isFalse();
		assertThat(payments.failIfPending(t.getId())).isFalse();

		assertThat(eventCount()).isEqualTo(before);
		assertThat(webhookCount()).isEqualTo(1);
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
	}
}
