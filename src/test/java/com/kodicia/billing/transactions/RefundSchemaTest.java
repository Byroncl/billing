package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.domain.Transaction;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * V28, V29 and V31 at the SQL level (H2 here, PostgreSQL through the {@code Pg} subclass): every constraint of the refunds table and
 * the CHECK of {@code transactions.refunded_amount}. One violation per test: on PostgreSQL a failed statement aborts the
 * surrounding transaction.
 */
public class RefundSchemaTest extends RefundTestSupport {

	private Refund save(Merchant m, Transaction t, String amount, RequesterKind kind, long requesterId, String key) {
		return refundRepository.saveAndFlush(Refund.request(m.tenant().getId(), t.getId(), new BigDecimal(amount),
				RefundReason.OTHER, kind, requesterId, key, key == null ? null : "hash-" + key, Instant.now()));
	}

	// ---- transactions.refunded_amount ----

	@Test
	void refundedAmountStartsAtZeroAndTheEntityReadsItBack() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
		assertThat(transactions.findById(t.getId()).orElseThrow().getRefundedAmount()).isEqualByComparingTo("0.00");
	}

	@Test
	void refundedAmountCanReachButNotPassTheTransactionAmount() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		jdbc.update("update transactions set refunded_amount = amount where id = ?", t.getId());

		assertThat(refundedAmountOf(t)).isEqualByComparingTo("25.00");
		assertThatThrownBy(() -> jdbc.update("update transactions set refunded_amount = amount + 0.01 where id = ?", t.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void refundedAmountCannotBeNegative() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> jdbc.update("update transactions set refunded_amount = -0.01 where id = ?", t.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	// ---- refunds ----

	@Test
	void aRefundIsStoredWithAllItsColumns() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		Refund saved = save(m, t, "10.00", RequesterKind.API_KEY, m.key().getId(), "key-1");

		assertThat(jdbc.queryForMap("select status, reason_code, failure_code, requested_by_kind, idempotency_key, version "
				+ "from refunds where id = ?", saved.getId())).containsEntry("STATUS", "REQUESTED")
				.containsEntry("REASON_CODE", "OTHER").containsEntry("FAILURE_CODE", null)
				.containsEntry("REQUESTED_BY_KIND", "API_KEY").containsEntry("IDEMPOTENCY_KEY", "key-1");
	}

	@Test
	void theAmountMustBePositive() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> save(m, t, "0.00", RequesterKind.API_KEY, m.key().getId(), null))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void aFailureCodeIsRequiredExactlyWhenTheRefundIsFailed() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund saved = save(m, t, "10.00", RequesterKind.API_KEY, m.key().getId(), null);

		assertThatThrownBy(() -> jdbc.update("update refunds set failure_code = 'WINDOW_CLOSED' where id = ?", saved.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void aFailedRefundWithoutAFailureCodeIsRejected() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund saved = save(m, t, "10.00", RequesterKind.API_KEY, m.key().getId(), null);

		assertThatThrownBy(() -> jdbc.update("update refunds set status = 'FAILED' where id = ?", saved.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void anUnknownStatusIsRejected() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund saved = save(m, t, "10.00", RequesterKind.API_KEY, m.key().getId(), null);

		assertThatThrownBy(() -> jdbc.update("update refunds set status = 'DONE' where id = ?", saved.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void anUnknownFailureCodeIsRejected() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund saved = save(m, t, "10.00", RequesterKind.API_KEY, m.key().getId(), null);

		assertThatThrownBy(() -> jdbc.update("update refunds set status = 'FAILED', failure_code = 'WHATEVER' where id = ?",
				saved.getId())).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void anIdempotencyKeyIsUniquePerRequesterAndSeveralRequestsWithoutKeyAreFine() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		save(m, t, "1.00", RequesterKind.API_KEY, m.key().getId(), "key-1");
		save(m, t, "1.00", RequesterKind.API_KEY, m.key().getId() + 1000, "key-1");
		save(m, t, "1.00", RequesterKind.PLATFORM_USER, m.key().getId(), "key-1");
		save(m, t, "1.00", RequesterKind.API_KEY, m.key().getId(), null);
		save(m, t, "1.00", RequesterKind.API_KEY, m.key().getId(), null);

		assertThat(refundRepository.findByRequestedByKindAndRequestedByIdAndIdempotencyKey(RequesterKind.API_KEY,
				m.key().getId(), "key-1")).isPresent();
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isEqualTo(5L);
	}

	@Test
	void theSameKeyOfTheSameRequesterIsRejected() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		save(m, t, "1.00", RequesterKind.API_KEY, m.key().getId(), "key-1");

		assertThatThrownBy(() -> save(m, t, "2.00", RequesterKind.API_KEY, m.key().getId(), "key-1"))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void aKeyWithoutItsHashIsRejectedByTheDatabaseToo() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund saved = save(m, t, "10.00", RequesterKind.API_KEY, m.key().getId(), null);

		assertThatThrownBy(() -> jdbc.update("update refunds set idempotency_key = 'k' where id = ?", saved.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void theRefundIsTiedToItsTransactionAndTenant() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> jdbc.update("insert into refunds (public_id, tenant_id, transaction_id, amount, status, "
				+ "reason_code, requested_by_kind, requested_by_id, created_at, updated_at) values (?, ?, ?, 1, 'REQUESTED', "
				+ "'OTHER', 'API_KEY', 1, now(), now())", java.util.UUID.randomUUID(), m.tenant().getId(), t.getId() + 100000))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void aTenantUserIsARequesterKindOfItsOwnAndItsKeysStayApartFromTheOtherKindsWithTheSameId() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		long sameId = m.key().getId();

		save(m, t, "1.00", RequesterKind.API_KEY, sameId, "key-1");
		save(m, t, "1.00", RequesterKind.PLATFORM_USER, sameId, "key-1");
		save(m, t, "1.00", RequesterKind.TENANT_USER, sameId, "key-1");

		assertThat(jdbc.queryForObject("select count(*) from refunds where idempotency_key = 'key-1'", Long.class)).isEqualTo(3L);
		assertThatThrownBy(() -> save(m, t, "2.00", RequesterKind.TENANT_USER, sameId, "key-1"))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void anUnknownRequesterKindIsStillRejected() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund saved = save(m, t, "10.00", RequesterKind.TENANT_USER, 1L, null);

		assertThatThrownBy(() -> jdbc.update("update refunds set requested_by_kind = 'ROBOT' where id = ?", saved.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}
}
