package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.service.PendingTransactionReconciler;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * End-to-end with REAL commits (no test-managed transaction): the pay request, the worker and the reconciler each
 * run in their own database transactions, as in production.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class ChargeCommittedFlowTest extends TransactionsTestSupport {

	@Autowired
	OutboxWorker worker;
	@Autowired
	OutboxService outbox;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	PendingTransactionReconciler reconciler;
	@Autowired
	FakeGatewayAdapter adapter;
	@Autowired
	PaymentService payments;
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
		java.util.List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
				Long.class, tenantId);
		jdbc.update("delete from outbox_jobs");
		jdbc.update("delete from transactions where tenant_id = ?", tenantId);
		jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
		jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	private Transaction payAndReload() throws Exception {
		Seeded s = seedOpenSession(merchant, "15.00");
		mvc.perform(post("/api/v1/checkout/session/pay").headers(widgetHeaders(s.token()))).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PENDING"));
		return transactions.findAll().stream().filter(t -> t.getTenantId().equals(merchant.tenant().getId()))
				.findFirst().orElseThrow();
	}

	private OutboxJob job(Transaction t) {
		return jobs.findByTypeAndAggregateId("CHARGE", t.getId()).orElseThrow();
	}

	private Transaction reload(Transaction t) {
		return transactions.findById(t.getId()).orElseThrow();
	}

	private void makeDueNow(OutboxJob job) {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), job.getId());
	}

	@Test
	void rollingBackThePayRollsBackTheTransactionTheSessionAndTheJobTogether() {
		Seeded s = seedOpenSession(merchant, "15.00");
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
			// payments.open joins this transaction: it is the unit that pay commits atomically.
			payments.open(s.session().getId());
			assertThat(jdbc.queryForObject("select count(*) from outbox_jobs", Long.class))
					.as("the job exists inside the open transaction").isEqualTo(1);
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		assertThat(jobs.count()).isZero();
		assertThat(transactions.findAll().stream()
				.filter(t -> t.getTenantId().equals(merchant.tenant().getId()))).isEmpty();
		assertThat(jdbc.queryForObject("select status from checkout_sessions where id = ?", String.class,
				s.session().getId())).isEqualTo("OPEN");
	}

	@Test
	void aCommittedPayHasItsTransactionSessionAndJobTogether() throws Exception {
		Transaction t = payAndReload();
		assertThat(jobs.count()).isEqualTo(1);
		assertThat(job(t).getAggregateId()).isEqualTo(t.getId());
		assertThat(jdbc.queryForObject("select status from checkout_sessions where tenant_id = ?", String.class,
				merchant.tenant().getId())).isEqualTo("COMPLETED");
	}

	@Test
	void payCommitsTheJobAndTheWorkerChargesOutsideAnyDatabaseTransaction() throws Exception {
		Transaction t = payAndReload();
		assertThat(adapter.calls).as("pay does not call the adapter").isEmpty();
		assertThat(job(t).getStatus()).isEqualTo(OutboxStatus.PENDING);

		assertThat(worker.runOnce()).isEqualTo(1);

		assertThat(adapter.calls).hasSize(1);
		assertThat(adapter.transactionActive).as("the adapter is never called inside a DB transaction")
				.containsExactly(false);
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(job(t).getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void aChargeLostToACrashIsRecoveredFromTheGatewayInsteadOfRepeated() throws Exception {
		Transaction t = payAndReload();
		Map<String, ChargeResult> gateway = new HashMap<>();
		adapter.behaviour = r -> {
			gateway.putIfAbsent(r.idempotencyKey(), ChargeResult.approved("gw-1"));
			throw new IllegalStateException("connection reset");
		};
		adapter.lookup = q -> Optional.ofNullable(gateway.get(q.idempotencyKey()));

		worker.runOnce();
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.PENDING);
		OutboxJob retried = job(t);
		assertThat(retried.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(retried.getAttempts()).isEqualTo(1);

		makeDueNow(retried);
		worker.runOnce();

		assertThat(adapter.calls).as("one charge only").hasSize(1);
		assertThat(adapter.events).containsExactly("charge", "query");
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(reload(t).getGatewayReference()).isEqualTo("gw-1");
		assertThat(job(t).getStatus()).isEqualTo(OutboxStatus.DONE);
	}

	@Test
	void aBackendKilledMidChargeIsPickedUpAgainAsDoubtful() throws Exception {
		Transaction t = payAndReload();
		// The worker claimed the job and the process died: the job stays PROCESSING with an old lock.
		assertThat(outbox.claimDue()).hasSize(1);
		jdbc.update("update outbox_jobs set locked_at = ? where id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofMinutes(30))), job(t).getId());
		assertThat(worker.runOnce()).as("a PROCESSING job is not claimable").isZero();

		assertThat(reconciler.reconcile().requeued()).isEqualTo(1);
		adapter.lookup = q -> Optional.of(ChargeResult.declined("d-1"));
		assertThat(worker.runOnce()).isEqualTo(1);

		assertThat(adapter.events).containsExactly("query");
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.DECLINED);
	}

	@Test
	void exhaustedAttemptsEndDeadAndFailTheTransaction() throws Exception {
		Transaction t = payAndReload();
		adapter.behaviour = r -> {
			throw new IllegalStateException("down");
		};
		jdbc.update("update outbox_jobs set attempts = max_attempts - 1 where id = ?", job(t).getId());
		worker.runOnce();
		assertThat(job(t).getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(reload(t).getStatus()).isEqualTo(TransactionStatus.FAILED);
	}
}
