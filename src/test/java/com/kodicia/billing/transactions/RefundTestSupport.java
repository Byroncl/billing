package com.kodicia.billing.transactions;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.RefundRepository;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import com.kodicia.billing.transactions.service.RefundService;
import com.kodicia.billing.transactions.service.RefundService.CreateRefund;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * Shared set-up of the refund tests (T35a): the real Payphone adapter against the loopback FAKE server (the real Payphone is
 * never reached), the test-only BANKPAY provider (partial reversals, no same-day limit) registered through the normal registry,
 * and a hand-driven clock. Every refund test class shares ONE Spring context through this base. Local time of the Payphone
 * reversal window is America/Guayaquil (UTC-5, no daylight saving): {@link #START} is 10:00 there.
 */
@Import({ BankPayProvider.Config.class, RefundTestSupport.ClockConfig.class })
public abstract class RefundTestSupport extends PayphoneTestSupport {

	/** 2026-03-10 10:00 in Guayaquil. */
	static final Instant START = Instant.parse("2026-03-10T15:00:00Z");
	/** The same day at 20:00 Guayaquil: the reversal cutoff, exclusive. */
	static final Instant CUTOFF = Instant.parse("2026-03-11T01:00:00Z");
	static final String BANK_TOKEN = "bank-TOKEN-SECRET-789";

	@TestConfiguration
	static class ClockConfig {
		@Bean
		@Primary
		MutableClock refundClock() {
			return new MutableClock(START);
		}
	}

	@Autowired
	MutableClock clock;
	@Autowired
	RefundService refunds;
	@Autowired
	RefundRepository refundRepository;
	@Autowired
	TransactionEventRepository events;
	@Autowired
	BankPayProvider.Adapter bankPay;
	@Autowired
	jakarta.persistence.EntityManager entityManager;

	/** Writes pending changes and empties the persistence context, so later reads see what raw SQL changed. */
	void detachAll() {
		entityManager.flush();
		entityManager.clear();
	}

	@BeforeEach
	void resetRefundDoubles() {
		clock.set(START);
		bankPay.reset();
	}

	/** A merchant on the test-only BANKPAY gateway (REVERSAL partial, no same-day limit). */
	Merchant bankPayMerchant(Capability... disabled) {
		Merchant base = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Gateway gateway = gateways.findAll().stream().filter(g -> g.getCode().equals(BankPayProvider.CODE)).findFirst()
				.orElseGet(() -> gateways.saveAndFlush(Gateway.create(BankPayProvider.CODE, "BankPay", null)));
		TenantGateway tg = TenantGateway.create(base.tenant().getId(), gateway,
				cipher.encrypt("{\"merchantCode\":\"M-1\",\"token\":\"" + BANK_TOKEN + "\"}"));
		tg.replaceDisabledCapabilities(Set.of(disabled));
		return new Merchant(base.tenant(), base.apiKey(), gateway, tenantGateways.saveAndFlush(tg), base.key());
	}

	/** An APPROVED transaction (approved at {@link #START}) with a short client reference and its APPROVED history event. */
	Transaction approved(Merchant m, String amount) {
		return approved(m, amount, START);
	}

	Transaction approved(Merchant m, String amount, Instant approvedAt) {
		Seeded s = seedSession(m.tenant(), m.key(), m.tenantGateway(), amount, approvedAt.plusSeconds(900));
		Transaction t = Transaction.create(m.tenant().getId(), m.tenantGateway().getId(), s.session().getId(), "order-1",
				new BigDecimal(amount), "desc", Map.of("k", "v"), approvedAt.minusSeconds(60));
		t.assignGatewayClientRef(UUID.randomUUID().toString().replace("-", "").substring(0, 14).toUpperCase());
		t.transitionTo(EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.WORKER, "3", "pp-" + UUID.randomUUID(),
				approvedAt);
		t = transactions.saveAndFlush(t);
		events.save(TransactionEvent.record(t.getId(), TransactionStatus.PENDING, EventType.APPROVED,
				ReasonCode.PROVIDER_APPROVED, Source.WORKER, "3", approvedAt));
		return t;
	}

	/** A transaction in another status (no client reference needed: it can never be refunded). */
	Transaction inStatus(Merchant m, String amount, TransactionStatus status) {
		return seedTransaction(m, "order-x", amount, status, START);
	}

	CreateRefund request(Merchant m, Transaction t, String amount) {
		return request(m, t, amount, null);
	}

	CreateRefund request(Merchant m, Transaction t, String amount, String idempotencyKey) {
		return new CreateRefund(m.tenant().getId(), t.getPublicId(), amount == null ? null : new BigDecimal(amount),
				RefundReason.CUSTOMER_REQUEST, RequesterKind.API_KEY, m.key().getId(), idempotencyKey);
	}

	Refund reload(Refund r) {
		return refundRepository.findById(r.getId()).orElseThrow();
	}

	String refundStatusOf(Refund r) {
		return jdbc.queryForObject("select status from refunds where id = ?", String.class, r.getId());
	}

	String failureCodeOf(Refund r) {
		return jdbc.queryForObject("select failure_code from refunds where id = ?", String.class, r.getId());
	}

	BigDecimal refundedAmountOf(Transaction t) {
		return jdbc.queryForObject("select refunded_amount from transactions where id = ?", BigDecimal.class, t.getId());
	}

	long refundJobs(Refund r) {
		return jobCount("REFUND", r.getId());
	}

	/** The history of the transaction as {@code TYPE|REASON|SOURCE|FROM>TO}, oldest first, for the refund events only. */
	List<String> refundEvents(Transaction t) {
		return jdbc.queryForList("select event_type || '|' || coalesce(reason_code, '-') || '|' || source || '|' || "
				+ "from_status || '>' || to_status from transaction_events where transaction_id = ? "
				+ "and event_type like 'REFUND_%' order by occurred_at, id", String.class, t.getId());
	}

	void makeRefundJobDue(Refund r) {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = 'REFUND' and aggregate_id = ?",
				Timestamp.from(clock.instant().minusSeconds(1)), r.getId());
	}

	/** Runs the worker until nothing is due (bounded), returning how many jobs it claimed in total. */
	int drain() {
		int total = 0;
		for (int i = 0; i < 20; i++) {
			int n = worker.runOnce();
			total += n;
			if (n == 0) {
				break;
			}
		}
		return total;
	}
}
