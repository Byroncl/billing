package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.CheckoutSessionLookup;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionStatus;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

public class CheckoutWidgetApiTest extends TransactionsTestSupport {

	static final String SESSION = "/api/v1/checkout/session";
	static final String PAY = SESSION + "/pay";

	@Autowired
	FakeGatewayAdapter adapter;
	@Autowired
	CheckoutSessionLookup lookup;
	@Autowired
	OutboxWorker worker;
	@Autowired
	OutboxJobRepository jobs;
	@jakarta.persistence.PersistenceContext
	jakarta.persistence.EntityManager entityManager;

	@BeforeEach
	void reset() {
		adapter.reset();
	}

	private Merchant merchantWithoutAdapter() {
		return merchant(ApiKeyScope.TRANSACTIONS_READ);
	}

	/** Pay is asynchronous now: the charge happens when the worker runs the job. */
	private void runWorker() {
		worker.runOnce();
		transactions.flush();
	}

	private OutboxJob jobOf(Transaction t) {
		return jobs.findByTypeAndAggregateId("CHARGE", t.getId()).orElseThrow();
	}

	private ResultActions pay(String token) throws Exception {
		var req = post(PAY);
		if (token != null) {
			req = req.headers(widgetHeaders(token));
		}
		return mvc.perform(req);
	}

	@Test
	void lookupBeanIsTheTransactionsImplementation() {
		assertThat(lookup).isInstanceOf(com.kodicia.billing.transactions.service.CheckoutSessionLookupAdapter.class);
	}

	@Test
	void tokenIsRequired() throws Exception {
		mvc.perform(get(SESSION)).andExpect(status().isUnauthorized());
		mvc.perform(get(SESSION).headers(widgetHeaders("chk_unknown"))).andExpect(status().isUnauthorized());
		pay(null).andExpect(status().isUnauthorized());
		pay("chk_unknown").andExpect(status().isUnauthorized());
	}

	@Test
	void sessionViewIsPublicOnly() throws Exception {
		Merchant m = merchantWithoutAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		String body = mvc.perform(get(SESSION).headers(widgetHeaders(s.token()))).andExpect(status().isOk())
				.andExpect(jsonPath("$.amount").value(15.0)).andExpect(jsonPath("$.currency").value("USD"))
				.andExpect(jsonPath("$.description").value("A description"))
				.andExpect(jsonPath("$.gatewayCode").value(m.code()))
				.andExpect(jsonPath("$.gatewayName").value("Gateway name")).andExpect(jsonPath("$.status").value("OPEN"))
				.andExpect(jsonPath("$.expiresAt").exists()).andExpect(jsonPath("$.metadata").doesNotExist())
				.andExpect(jsonPath("$.externalId").doesNotExist()).andExpect(jsonPath("$.tenantId").doesNotExist())
				.andExpect(jsonPath("$.tenantPublicId").doesNotExist()).andExpect(jsonPath("$.publicId").doesNotExist())
				.andExpect(jsonPath("$.id").doesNotExist()).andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("order-1").doesNotContain(s.token())
				.doesNotContain(m.tenant().getSlug());
	}

	@Test
	void expiredSessionIs410ForReadAndPay() throws Exception {
		Merchant m = merchantWithoutAdapter();
		Seeded s = seedSession(m, "5.00", Instant.now().minusSeconds(1));
		mvc.perform(get(SESSION).headers(widgetHeaders(s.token()))).andExpect(status().isGone());
		pay(s.token()).andExpect(status().isGone());
		assertThat(transactions.count()).isZero();
	}

	@Test
	void payWithoutAdapterLeavesTransactionPendingAndCompletesSession() throws Exception {
		Merchant m = merchantWithoutAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		String json = pay(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.transactionPublicId").exists()).andReturn().getResponse().getContentAsString();
		Transaction t = transactions.findAll().get(0);
		assertThat(json).contains(t.getPublicId().toString());
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
		assertThat(t.getTenantId()).isEqualTo(m.tenant().getId());
		assertThat(t.getCheckoutSessionId()).isEqualTo(s.session().getId());
		assertThat(t.getExternalId()).isEqualTo("order-1");
		assertThat(t.getAmount()).isEqualByComparingTo("15.00");
		assertThat(t.getMetadata()).containsEntry("plan", "pro");
		assertThat(t.getGatewayReference()).isNull();
		sessions.flush();
		assertThat(sessions.findById(s.session().getId()).orElseThrow().getStatus())
				.isEqualTo(CheckoutSessionStatus.COMPLETED);
		// With no adapter registered for the gateway the job is skipped and the transaction stays PENDING.
		assertThat(jobOf(t).getStatus()).isEqualTo(OutboxStatus.PENDING);
		runWorker();
		assertThat(jobOf(t).getStatus()).isEqualTo(OutboxStatus.SKIPPED);
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
	}

	@Test
	void payQueuesAChargeJobAndNeverCallsTheAdapterInline() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.transactionPublicId").exists());
		Transaction t = transactions.findAll().get(0);
		assertThat(adapter.calls).isEmpty();
		assertThat(adapter.queries).isEmpty();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
		OutboxJob job = jobOf(t);
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).isZero();
		assertThat(job.getPayload()).isNull();
	}

	@Test
	void rejectedPaysQueueNoJob() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "50.00");
		setLimits(m, "10.00", null, null);
		pay(s.token()).andExpect(status().isUnprocessableContent());
		assertThat(jobs.count()).isZero();
	}

	@Test
	void secondPayAndReadAfterPayAre410() throws Exception {
		Merchant m = merchantWithoutAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		pay(s.token()).andExpect(status().isOk());
		pay(s.token()).andExpect(status().isGone());
		mvc.perform(get(SESSION).headers(widgetHeaders(s.token()))).andExpect(status().isGone());
		assertThat(transactions.count()).isEqualTo(1);
	}

	@Test
	void approvedResultIsMappedWithReference() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		adapter.behaviour = r -> ChargeResult.approved("gw-ref-77");
		pay(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
		Transaction t = transactions.findAll().get(0);
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
		runWorker();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(t.getGatewayReference()).isEqualTo("gw-ref-77");
		assertThat(jobOf(t).getStatus()).isEqualTo(OutboxStatus.DONE);
		assertThat(adapter.calls).hasSize(1);
		ChargeRequest call = adapter.calls.get(0);
		assertThat(call.idempotencyKey()).isEqualTo(t.getPublicId().toString());
		assertThat(call.amount()).isEqualByComparingTo("15.00");
		assertThat(call.currency()).isEqualTo("USD");
		assertThat(call.externalId()).isEqualTo("order-1");
		assertThat(call.transactionPublicId()).isEqualTo(t.getPublicId());
		assertThat(call.credentials()).contains("gw-secret");
		assertThat(call.toString()).doesNotContain("gw-secret");
	}

	@Test
	void declinedAndFailedResultsAreMapped() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded declined = seedOpenSession(m, "5.00");
		adapter.behaviour = r -> ChargeResult.declined("d-1");
		pay(declined.token()).andExpect(jsonPath("$.status").value("PENDING"));
		runWorker();
		Seeded failed = seedOpenSession(m, "5.00");
		adapter.behaviour = r -> ChargeResult.failed(null);
		pay(failed.token()).andExpect(jsonPath("$.status").value("PENDING"));
		runWorker();
		assertThat(transactions.findAll()).extracting(Transaction::getStatus)
				.containsExactlyInAnyOrder(TransactionStatus.DECLINED, TransactionStatus.FAILED);
		// Explicit gateway outcomes are final: both CHARGE jobs are done, nothing is retried. (Each final status also
		// queues a WEBHOOK job, which is not part of this charge behaviour: see WebhookEnqueueTest.)
		assertThat(jobs.findAll().stream().filter(j -> j.getType().equals("CHARGE"))).extracting(OutboxJob::getStatus)
				.hasSize(2).containsOnly(OutboxStatus.DONE);
	}

	@Test
	void adapterExceptionIsRetriedThenFailedWithoutLeakingDetails() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "5.00");
		adapter.behaviour = r -> {
			throw new IllegalStateException("boom-secret-detail");
		};
		String body = pay(s.token()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
				.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("boom-secret-detail");
		Transaction t = transactions.findAll().get(0);
		runWorker();
		// A transient error is retried, not failed on the spot.
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.PENDING);
		OutboxJob job = jobOf(t);
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).isEqualTo(1);
		assertThat(job.getLastError()).doesNotContain("boom-secret-detail");
		// Once attempts are exhausted the job is DEAD and the transaction FAILED.
		jdbc.update("update outbox_jobs set attempts = max_attempts - 1, next_attempt_at = ? where id = ?",
				java.sql.Timestamp.from(Instant.now().minusSeconds(1)), job.getId());
		jobs.flush();
		jobs.findAll().forEach(j -> entityManager.refresh(j));
		runWorker();
		assertThat(t.getStatus()).isEqualTo(TransactionStatus.FAILED);
		assertThat(jobOf(t).getStatus()).isEqualTo(OutboxStatus.DEAD);
		assertThat(jobOf(t).getLastError()).doesNotContain("boom-secret-detail");
	}

	@Test
	void overlongGatewayReferenceIsTruncatedTo100() throws Exception {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "5.00");
		adapter.behaviour = r -> ChargeResult.approved("r".repeat(150));
		pay(s.token()).andExpect(status().isOk());
		runWorker();
		assertThat(transactions.findAll().get(0).getGatewayReference()).hasSize(100);
	}

	@Test
	void limitsAreRecheckedOnPay() throws Exception {
		Merchant m = merchantWithoutAdapter();
		Seeded s = seedOpenSession(m, "50.00");
		setLimits(m, "10.00", null, null);
		pay(s.token()).andExpect(status().isUnprocessableContent());
		assertThat(transactions.count()).isZero();
		sessions.flush();
		assertThat(sessions.findById(s.session().getId()).orElseThrow().getStatus())
				.isEqualTo(CheckoutSessionStatus.OPEN);
	}

	@Test
	void monthlyCountIsRecheckedOnPay() throws Exception {
		Merchant m = merchantWithoutAdapter();
		Seeded s = seedOpenSession(m, "5.00");
		setLimits(m, null, 1, null);
		seedTransaction(m, "other", "1.00", TransactionStatus.APPROVED, Instant.now());
		pay(s.token()).andExpect(status().isUnprocessableContent());
	}

	@Test
	void gatewayDisabledAfterSessionCreationIs409() throws Exception {
		Merchant m = merchantWithoutAdapter();
		Seeded s = seedOpenSession(m, "5.00");
		var tg = m.tenantGateway();
		tg.disable();
		tenantGateways.saveAndFlush(tg);
		pay(s.token()).andExpect(status().isConflict());
		assertThat(transactions.count()).isZero();
	}

	@Test
	void sessionOfOneTenantNeverPaysForAnother() throws Exception {
		Merchant a = merchantWithoutAdapter();
		Merchant b = merchantWithoutAdapter();
		Seeded sa = seedOpenSession(a, "5.00");
		pay(sa.token()).andExpect(status().isOk());
		assertThat(transactions.findAll()).singleElement()
				.satisfies(t -> assertThat(t.getTenantId()).isEqualTo(a.tenant().getId()))
				.satisfies(t -> assertThat(t.getTenantId()).isNotEqualTo(b.tenant().getId()));
	}

	@Test
	void completedSessionEntityRejectsReuse() {
		Merchant m = merchantWithoutAdapter();
		CheckoutSession s = seedOpenSession(m, "5.00").session();
		s.complete();
		assertThat(s.getStatus()).isEqualTo(CheckoutSessionStatus.COMPLETED);
		org.assertj.core.api.Assertions.assertThatThrownBy(s::complete).isInstanceOf(IllegalStateException.class);
	}
}
