package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.transactions.domain.IdempotencyKeyReusedException;
import com.kodicia.billing.transactions.domain.InvalidIdempotencyKeyException;
import com.kodicia.billing.transactions.domain.InvalidRefundAmountException;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundRefusedException;
import com.kodicia.billing.transactions.domain.RefundRefusedException.Refusal;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.RefundService.Created;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The rules of creating a refund (T35a): what is validated, in which order, what is written in the SAME database transaction
 * (the REQUESTED refund, its REFUND job and its history event) and what is never touched (the transaction status, the provider).
 * The provider is only ever the FAKE: no request reaches it from this class.
 */
public class RefundServiceTest extends RefundTestSupport {

	// ---- the happy path and what it writes ----

	@Test
	void aFullRefundIsRecordedWithItsJobAndItsHistoryEventAndTheStatusIsUntouched() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");

		Created created = refunds.create(request(m, t, null));

		Refund refund = reload(created.refund());
		assertThat(created.replayed()).isFalse();
		assertThat(created.transactionPublicId()).isEqualTo(t.getPublicId());
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.REQUESTED);
		assertThat(refund.getAmount()).isEqualByComparingTo("25.00");
		assertThat(refund.getTenantId()).isEqualTo(m.tenant().getId());
		assertThat(refund.getRequestedByKind()).isEqualTo(RequesterKind.API_KEY);
		assertThat(refund.getRequestedById()).isEqualTo(m.key().getId());
		assertThat(refund.getFailureCode()).isNull();
		assertThat(refundJobs(refund)).isEqualTo(1);
		assertThat(jobStatus("REFUND", refund.getId())).isEqualTo("PENDING");
		// The window of a same-day provider ends at its cutoff: the job ends there too.
		assertThat(jdbc.queryForObject("select deadline_at from outbox_jobs where type = 'REFUND' and aggregate_id = ?",
				java.sql.Timestamp.class, refund.getId()).toInstant()).isEqualTo(CUTOFF);
		assertThat(refundEvents(t)).containsExactly("REFUND_REQUESTED|REFUND_CUSTOMER_REQUEST|API|APPROVED>APPROVED");
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
		assertThat(PAYPHONE.requests).as("creating a refund never calls the provider").isEmpty();
	}

	@Test
	void aProviderWithoutAWindowGetsAJobWithoutADeadline() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		Refund refund = refunds.create(request(m, t, "10.00")).refund();

		assertThat(jdbc.queryForObject("select deadline_at from outbox_jobs where type = 'REFUND' and aggregate_id = ?",
				Object.class, refund.getId())).isNull();
	}

	@Test
	void anAmountWithoutDecimalsIsStoredAtScaleTwo() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		Refund refund = refunds.create(request(m, t, "10")).refund();

		assertThat(reload(refund).getAmount().toPlainString()).isEqualTo("10.00");
	}

	@Test
	void theRefundableAmountIsWhatIsLeftAfterCompletedAndInFlightRefunds() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "100.00");
		assertThat(refunds.refundableAmount(t)).isEqualByComparingTo("100.00");

		refunds.create(request(m, t, "30.00"));
		assertThat(refunds.refundableAmount(transactions.findById(t.getId()).orElseThrow()))
				.as("an in-flight refund reserves its amount").isEqualByComparingTo("70.00");
	}

	// ---- validation ----

	@ParameterizedTest
	@EnumSource(value = TransactionStatus.class, names = { "APPROVED" }, mode = EnumSource.Mode.EXCLUDE)
	void onlyAnApprovedTransactionCanBeRefunded(TransactionStatus status) {
		Merchant m = bankPayMerchant();
		Transaction t = inStatus(m, "25.00", status);

		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.hasMessage("Only an approved transaction can be refunded.")
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.TRANSACTION_NOT_APPROVED);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'REFUND'", Long.class)).isZero();
	}

	@Test
	void anUnknownTransactionAndAnotherTenantsTransactionAreNotFound() {
		Merchant m = bankPayMerchant();
		Merchant other = bankPayMerchant();
		Transaction theirs = approved(other, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, theirs, null))).isInstanceOf(TransactionNotFoundException.class);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "0", "0.00", "-1.00", "10.001", "10.999" })
	void anAmountThatIsNotPositiveWithAtMostTwoDecimalsIsRefusedBeforeAnythingIsLocked(String amount) {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, t, amount))).isInstanceOf(InvalidRefundAmountException.class)
				.hasMessage("The refund amount must be positive with at most 2 decimals.");
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isZero();
	}

	@Test
	void aMalformedIdempotencyKeyIsRefused() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, t, null, "not valid!"))).isInstanceOf(InvalidIdempotencyKeyException.class);
	}

	// ---- capabilities ----

	@Test
	void aGatewayWithoutReversalRefusesAndNeverReachesAnAdapter() {
		Merchant m = fakeLinkMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.hasMessage("The gateway does not support refunds for this tenant.")
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.CAPABILITY_UNAVAILABLE);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isZero();
	}

	@Test
	void aGatewayWithoutAnyAdapterRefuses() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.CAPABILITY_UNAVAILABLE);
	}

	@Test
	void aTenantThatDisabledReversalRefusesEvenThoughTheAdapterHasIt() {
		Merchant m = bankPayMerchant(Capability.REVERSAL);
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.CAPABILITY_UNAVAILABLE);
		assertThat(bankPay.reversals).isEmpty();
	}

	@Test
	void aPartialAmountIsRefusedBeforeAnyProviderCallWhenTheCapabilityDoesNotDeclareIt() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, t, "10.00"))).isInstanceOf(RefundRefusedException.class)
				.hasMessage("The gateway only refunds the whole transaction amount.")
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.PARTIAL_NOT_SUPPORTED);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isZero();
		assertThat(PAYPHONE.requests).isEmpty();
	}

	@Test
	void theWholeAmountIsNotPartialEvenWhenWrittenExplicitly() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");

		Refund refund = refunds.create(request(m, t, "25")).refund();

		assertThat(reload(refund).getAmount()).isEqualByComparingTo("25.00");
	}

	@Test
	void aProviderThatDeclaresPartialAcceptsSeveralPartialRefundsUpToTheAmount() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		refunds.create(request(m, t, "10.00"));
		refunds.create(request(m, t, "10.00"));
		refunds.create(request(m, t, "5.00"));

		assertThatThrownBy(() -> refunds.create(request(m, t, "0.01"))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.AMOUNT_EXCEEDS_REFUNDABLE);
		assertThat(jdbc.queryForObject("select count(*) from refunds where transaction_id = ?", Long.class, t.getId()))
				.isEqualTo(3L);
	}

	// ---- the refundable amount ----

	@Test
	void anAmountAboveTheRefundableIsRefusedAndAFullRequestWithNothingLeftToo() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		assertThatThrownBy(() -> refunds.create(request(m, t, "25.01"))).isInstanceOf(RefundRefusedException.class)
				.hasMessage("The amount exceeds what can still be refunded for this transaction.");

		refunds.create(request(m, t, "20.00"));
		assertThatThrownBy(() -> refunds.create(request(m, t, "5.01"))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.AMOUNT_EXCEEDS_REFUNDABLE);
		// An omitted amount means "everything that is left": 5.00 now, then nothing.
		Refund rest = refunds.create(request(m, t, null)).refund();
		assertThat(reload(rest).getAmount()).isEqualByComparingTo("5.00");
		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.AMOUNT_EXCEEDS_REFUNDABLE);
	}

	@Test
	void aFailedRefundGivesItsAmountBack() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund first = refunds.create(request(m, t, null)).refund();
		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class);

		jdbc.update("update refunds set status = 'FAILED', failure_code = 'PROVIDER_REJECTED' where id = ?", first.getId());

		Refund second = refunds.create(request(m, t, null)).refund();
		assertThat(reload(second).getAmount()).isEqualByComparingTo("25.00");
	}

	// ---- the cutoff, with a controllable clock ----

	@Test
	void theCutoffIsExclusiveInTheCapabilitysZone() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");

		clock.set(CUTOFF.minusSeconds(1)); // 19:59:59 local
		Refund allowed = refunds.create(request(m, t, null)).refund();
		assertThat(allowed.getStatus()).isEqualTo(RefundStatus.REQUESTED);

		jdbc.update("update refunds set status = 'FAILED', failure_code = 'PROVIDER_REJECTED' where id = ?", allowed.getId());
		clock.set(CUTOFF); // 20:00:00 local
		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.hasMessage("The gateway's refund window for this transaction has closed.")
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.WINDOW_CLOSED);
		assertThat(PAYPHONE.requests).as("a closed window is refused without any provider call").isEmpty();
	}

	@Test
	void theNextDayIsRefusedWhateverTheTime() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");

		clock.set(START.plus(Duration.ofDays(1))); // 10:00 the next day
		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.WINDOW_CLOSED);
		clock.set(Instant.parse("2026-03-11T05:00:01Z")); // 00:00:01 the next day
		assertThatThrownBy(() -> refunds.create(request(m, t, null))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.WINDOW_CLOSED);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isZero();
	}

	@Test
	void theDayIsTheDayOfTheApprovalNotOfTheCreation() {
		Merchant m = payphoneMerchant();
		// Approved at 23:50 local on March 10, the clock is 00:10 local on March 11: a different day, refused.
		Transaction late = approved(m, "25.00", Instant.parse("2026-03-11T04:50:00Z"));
		clock.set(Instant.parse("2026-03-11T05:10:00Z"));

		assertThatThrownBy(() -> refunds.create(request(m, late, null))).isInstanceOf(RefundRefusedException.class)
				.extracting(e -> ((RefundRefusedException) e).refusal()).isEqualTo(Refusal.WINDOW_CLOSED);
		// A payment approved at 00:05 local on March 11 can still be reversed at 00:10 the same day.
		Transaction fresh = approved(m, "30.00", Instant.parse("2026-03-11T05:05:00Z"));
		assertThat(refunds.create(request(m, fresh, null)).refund().getStatus()).isEqualTo(RefundStatus.REQUESTED);
	}

	@Test
	void aProviderWithoutASameDayLimitRefundsDaysLater() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		clock.set(START.plus(Duration.ofDays(30)));

		assertThat(refunds.create(request(m, t, "10.00")).refund().getStatus()).isEqualTo(RefundStatus.REQUESTED);
	}

	// ---- idempotency ----

	@Test
	void theSameKeyAndTheSameRequestReplayTheStoredRefund() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		Created first = refunds.create(request(m, t, "10.00", "key-1"));
		Created again = refunds.create(request(m, t, "10", "key-1"));

		assertThat(first.replayed()).isFalse();
		assertThat(again.replayed()).isTrue();
		assertThat(again.refund().getPublicId()).isEqualTo(first.refund().getPublicId());
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isEqualTo(1L);
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'REFUND'", Long.class)).isEqualTo(1L);
		assertThat(refundEvents(t)).hasSize(1);
		assertThat(refunds.refundableAmount(transactions.findById(t.getId()).orElseThrow())).isEqualByComparingTo("15.00");
	}

	@Test
	void aReplayAnswersTheStoredRefundWhateverItsStateNow() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Created first = refunds.create(request(m, t, null, "key-1"));
		jdbc.update("update refunds set status = 'COMPLETED' where id = ?", first.refund().getId());
		jdbc.update("update transactions set refunded_amount = 25.00 where id = ?", t.getId());
		clock.set(START.plus(Duration.ofDays(3)));

		Created again = refunds.create(request(m, t, null, "key-1"));

		assertThat(again.replayed()).isTrue();
		assertThat(again.refund().getPublicId()).isEqualTo(first.refund().getPublicId());
		assertThat(refundStatusOf(again.refund())).isEqualTo("COMPLETED");
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isEqualTo(1L);
	}

	@Test
	void theSameKeyWithAnotherAmountReasonOrTransactionIsRefused() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Transaction other = approved(m, "40.00");
		refunds.create(request(m, t, "10.00", "key-1"));

		assertThatThrownBy(() -> refunds.create(request(m, t, "11.00", "key-1"))).isInstanceOf(IdempotencyKeyReusedException.class);
		assertThatThrownBy(() -> refunds.create(request(m, t, null, "key-1"))).isInstanceOf(IdempotencyKeyReusedException.class);
		assertThatThrownBy(() -> refunds.create(request(m, other, "10.00", "key-1")))
				.isInstanceOf(IdempotencyKeyReusedException.class);
		assertThatThrownBy(() -> refunds.create(new com.kodicia.billing.transactions.service.RefundService.CreateRefund(
				m.tenant().getId(), t.getPublicId(), new BigDecimal("10.00"),
				com.kodicia.billing.transactions.domain.RefundReason.FRAUD, RequesterKind.API_KEY, m.key().getId(), "key-1")))
				.isInstanceOf(IdempotencyKeyReusedException.class);
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isEqualTo(1L);
	}

	@Test
	void theKeyIsScopedPerApiKeyNotPerTenant() {
		Merchant m = bankPayMerchant();
		Merchant sibling = siblingKey(m, ApiKeyScope.TRANSACTIONS_READ);
		Transaction t = approved(m, "25.00");

		Created mine = refunds.create(request(m, t, "10.00", "key-1"));
		Created theirs = refunds.create(request(sibling, t, "10.00", "key-1"));

		assertThat(theirs.replayed()).isFalse();
		assertThat(theirs.refund().getPublicId()).isNotEqualTo(mine.refund().getPublicId());
		assertThat(jdbc.queryForObject("select count(*) from refunds", Long.class)).isEqualTo(2L);
	}

	@Test
	void aRequestWithoutAKeyIsNeverAReplay() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");

		Created a = refunds.create(request(m, t, "5.00"));
		Created b = refunds.create(request(m, t, "5.00"));

		assertThat(a.refund().getPublicId()).isNotEqualTo(b.refund().getPublicId());
	}
}
