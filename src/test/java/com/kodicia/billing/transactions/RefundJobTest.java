package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.transactions.adapter.ReversalResult;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.RefundSettlement;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The REFUND outbox job (T35a) against the FAKE provider doubles: the exact Payphone request, transient failures retried until the
 * cutoff or the attempts run out, permanent ones final, results applied once, the second provider through the same code path.
 * The Payphone reversal behaviour is UNVERIFIED against the real service: these tests prove OUR handling of what its public
 * documentation says, not what the service really does.
 */
public class RefundJobTest extends RefundTestSupport {

	@Autowired
	RefundSettlement settlement;

	private Refund fullRefund(Merchant m, Transaction t) {
		return refunds.create(request(m, t, null)).refund();
	}

	// ---- the exact Payphone request ----

	@Test
	void payphoneIsAskedToReverseByClientRefWithTheTenantsOwnToken() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);

		worker.runOnce();

		assertThat(PAYPHONE.requests).hasSize(1);
		var request = PAYPHONE.requests.get(0);
		assertThat(request.method()).isEqualTo("POST");
		assertThat(request.path()).isEqualTo("/api/Reverse/Client");
		assertThat(request.header("Authorization")).isEqualTo("Bearer " + TOKEN);
		assertThat(request.header("Content-Type")).startsWith("application/json");
		assertThat(request.body()).isEqualTo("{\"clientId\":\"" + t.getGatewayClientRef() + "\"}");
		assertThat(t.getGatewayClientRef()).hasSize(14);
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.COMPLETED);
		assertThat(capturedLogs()).doesNotContain(TOKEN).doesNotContain(STORE);
	}

	@Test
	void aConfirmedReversalCompletesTheRefundAndCountsItInOneStepWithoutChangingTheStatus() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);

		worker.runOnce();

		assertThat(refundStatusOf(refund)).isEqualTo("COMPLETED");
		assertThat(failureCodeOf(refund)).isNull();
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("25.00");
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(jobStatus("REFUND", refund.getId())).isEqualTo("DONE");
		assertThat(refundEvents(t)).containsExactly("REFUND_REQUESTED|REFUND_CUSTOMER_REQUEST|API|APPROVED>APPROVED",
				"REFUND_COMPLETED|REFUND_PROVIDER_CONFIRMED|WORKER|APPROVED>APPROVED");
		assertThat(refunds.refundableAmount(transactions.findById(t.getId()).orElseThrow())).isEqualByComparingTo("0.00");
	}

	// ---- permanent failures ----

	@Test
	void aProviderErrorCodeIsFinalWithoutRetry() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		PAYPHONE.reverse = r -> new Reply(400, "{\"message\":\"secret provider text\",\"errorCode\":20}");

		worker.runOnce();
		clock.advance(Duration.ofHours(1));
		worker.runOnce();

		assertThat(PAYPHONE.reverseRequests()).as("a permanent answer is never retried").hasSize(1);
		assertThat(refundStatusOf(refund)).isEqualTo("FAILED");
		assertThat(failureCodeOf(refund)).isEqualTo("PROVIDER_REJECTED");
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
		assertThat(jobStatus("REFUND", refund.getId())).isEqualTo("DONE");
		assertThat(refundEvents(t)).containsExactly("REFUND_REQUESTED|REFUND_CUSTOMER_REQUEST|API|APPROVED>APPROVED",
				"REFUND_FAILED|REFUND_PROVIDER_REJECTED|WORKER|APPROVED>APPROVED");
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(capturedLogs()).doesNotContain("secret provider text");
		assertThat(jdbc.queryForList("select last_error from outbox_jobs where type = 'REFUND'", String.class))
				.noneMatch(e -> e != null && e.contains("secret provider text"));
	}

	@Test
	void everyClientErrorAndAFalseAnswerIsPermanent() {
		for (Reply reply : new Reply[] { Reply.status(400), Reply.status(401), Reply.status(403), Reply.status(404),
				Reply.status(409), Reply.status(422), Reply.ok("false"), Reply.ok("{\"message\":\"x\",\"errorCode\":20}") }) {
			PAYPHONE.reset();
			Merchant m = payphoneMerchant();
			Transaction t = approved(m, "25.00");
			Refund refund = fullRefund(m, t);
			PAYPHONE.reverse = r -> reply;

			worker.runOnce();

			assertThat(refundStatusOf(refund)).as(reply.toString()).isEqualTo("FAILED");
			assertThat(failureCodeOf(refund)).as(reply.toString()).isEqualTo("PROVIDER_REJECTED");
		}
	}

	// ---- transient failures ----

	@Test
	void aServerErrorIsRetriedWithBackoffAndThenSucceeds() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		PAYPHONE.reverse = r -> Reply.status(503);

		worker.runOnce();

		assertThat(refundStatusOf(refund)).as("still in flight").isEqualTo("PROCESSING");
		assertThat(jobStatus("REFUND", refund.getId())).isEqualTo("PENDING");
		assertThat(jdbc.queryForObject("select attempts from outbox_jobs where type = 'REFUND'", Integer.class)).isEqualTo(1);
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
		assertThat(worker.runOnce()).as("not due yet").isZero();

		PAYPHONE.reverse = r -> Reply.ok("true");
		clock.advance(Duration.ofMinutes(1));
		worker.runOnce();

		assertThat(PAYPHONE.reverseRequests()).hasSize(2);
		assertThat(refundStatusOf(refund)).isEqualTo("COMPLETED");
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("25.00");
		assertThat(refundEvents(t)).hasSize(2);
	}

	@Test
	void aRateLimitIsTransientToo() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		PAYPHONE.reverse = r -> Reply.status(429);

		worker.runOnce();

		assertThat(refundStatusOf(refund)).isEqualTo("PROCESSING");
		assertThat(jobStatus("REFUND", refund.getId())).isEqualTo("PENDING");
	}

	@Test
	void transientFailuresAreRetriedUntilTheCutoffAndThenTheRefundFailsWithWindowClosedAndNoMoreCalls() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);
		PAYPHONE.reverse = r -> Reply.status(500);

		worker.runOnce();
		clock.set(CUTOFF.minusSeconds(2));
		worker.runOnce();
		assertThat(refundStatusOf(refund)).as("before the cutoff it is still retried").isEqualTo("PROCESSING");
		int callsBeforeCutoff = PAYPHONE.reverseRequests().size();

		clock.set(CUTOFF);
		worker.runOnce();

		assertThat(PAYPHONE.reverseRequests()).as("the provider is not called at or after the cutoff").hasSize(callsBeforeCutoff);
		assertThat(refundStatusOf(refund)).isEqualTo("FAILED");
		assertThat(failureCodeOf(refund)).isEqualTo("WINDOW_CLOSED");
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
		assertThat(refundEvents(t)).containsExactly("REFUND_REQUESTED|REFUND_CUSTOMER_REQUEST|API|APPROVED>APPROVED",
				"REFUND_FAILED|REFUND_WINDOW_CLOSED|WORKER|APPROVED>APPROVED");
	}

	@Test
	void aJobThatOnlyRunsAfterTheCutoffFailsWithoutCallingTheProvider() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = fullRefund(m, t);

		clock.set(CUTOFF.plusSeconds(30));
		worker.runOnce();

		assertThat(PAYPHONE.requests).isEmpty();
		assertThat(failureCodeOf(refund)).isEqualTo("WINDOW_CLOSED");
	}

	@Test
	void whenTheProviderStaysUnreachableTheAttemptsRunOutWithProviderUnreachable() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		bankPay.reversal = r -> {
			throw new IllegalStateException("provider down secret-text");
		};

		for (int i = 0; i < 8; i++) {
			assertThat(refundStatusOf(refund)).isNotEqualTo("FAILED");
			worker.runOnce();
			clock.advance(Duration.ofHours(13));
		}

		assertThat(bankPay.reversals).hasSize(8);
		assertThat(refundStatusOf(refund)).isEqualTo("FAILED");
		assertThat(failureCodeOf(refund)).isEqualTo("PROVIDER_UNREACHABLE");
		assertThat(jobStatus("REFUND", refund.getId())).isEqualTo("DEAD");
		assertThat(refundEvents(t)).containsExactly("REFUND_REQUESTED|REFUND_CUSTOMER_REQUEST|API|APPROVED>APPROVED",
				"REFUND_FAILED|PROVIDER_UNREACHABLE|SYSTEM|APPROVED>APPROVED");
		assertThat(jdbc.queryForObject("select last_error from outbox_jobs where type = 'REFUND'", String.class))
				.doesNotContain("secret-text");
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
	}

	@Test
	void whenTheCredentialsCannotBeReadTheAttemptsRunOutWithAttemptsExhausted() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		jdbc.update("update tenant_gateways set credentials_encrypted = 'garbage' where id = ?", m.tenantGateway().getId());
		detachAll();

		for (int i = 0; i < 8; i++) {
			worker.runOnce();
			clock.advance(Duration.ofHours(13));
		}

		assertThat(bankPay.reversals).isEmpty();
		assertThat(failureCodeOf(refund)).isEqualTo("ATTEMPTS_EXHAUSTED");
	}

	// ---- capabilities at run time ----

	@Test
	void aTenantThatDisabledReversalAfterTheRequestFailsTheRefundWithNotSupportedAndNoCall() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		m.tenantGateway().replaceDisabledCapabilities(java.util.Set.of(Capability.REVERSAL));
		tenantGateways.saveAndFlush(m.tenantGateway());

		worker.runOnce();

		assertThat(bankPay.reversals).isEmpty();
		assertThat(failureCodeOf(refund)).isEqualTo("NOT_SUPPORTED");
		assertThat(refundEvents(t).get(1)).isEqualTo("REFUND_FAILED|REFUND_NOT_SUPPORTED|WORKER|APPROVED>APPROVED");
	}

	@Test
	void anAdapterThatCannotReverseThisPaymentFailsTheRefundWithNotSupported() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		bankPay.reversal = r -> ReversalResult.notSupported();

		worker.runOnce();

		assertThat(failureCodeOf(refund)).isEqualTo("NOT_SUPPORTED");
	}

	// ---- results are applied once ----

	@Test
	void aResultIsAppliedOnlyOnceEvenIfItArrivesTwice() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		worker.runOnce();
		assertThat(refundStatusOf(refund)).isEqualTo("COMPLETED");

		assertThat(settlement.complete(refund.getId())).as("a second completion is refused").isFalse();
		assertThat(settlement.fail(refund.getId(), RefundFailureCode.PROVIDER_REJECTED, Source.WORKER))
				.as("a final refund never fails afterwards").isFalse();
		assertThat(settlement.markProcessing(refund.getId())).isFalse();

		assertThat(refundedAmountOf(t)).isEqualByComparingTo("10.00");
		assertThat(refundStatusOf(refund)).isEqualTo("COMPLETED");
		assertThat(refundEvents(t)).hasSize(2);
	}

	@Test
	void aFailedRefundCanNotBeCompletedLater() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		assertThat(settlement.fail(refund.getId(), RefundFailureCode.PROVIDER_REJECTED, Source.WORKER)).isTrue();

		assertThat(settlement.complete(refund.getId())).isFalse();

		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
		assertThat(failureCodeOf(refund)).isEqualTo("PROVIDER_REJECTED");
		assertThat(refundEvents(t)).hasSize(2);
	}

	@Test
	void aJobForAVanishedOrFinalRefundJustFinishes() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		settlement.fail(refund.getId(), RefundFailureCode.PROVIDER_REJECTED, Source.WORKER);

		worker.runOnce();

		assertThat(bankPay.reversals).as("a final refund is never sent to the provider").isEmpty();
		assertThat(jobStatus("REFUND", refund.getId())).isEqualTo("DONE");
	}

	// ---- the second provider: the same layer, other rules, no shared change ----

	@Test
	void theSecondProviderReversesAPartialAmountDaysLaterThroughTheSameLayer() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		clock.set(START.plus(Duration.ofDays(5)));
		Refund first = refunds.create(request(m, t, "10.00")).refund();
		Refund second = refunds.create(request(m, t, "15.00")).refund();

		drain();

		assertThat(bankPay.reversals).hasSize(2);
		var request = bankPay.reversals.get(0);
		assertThat(request.amount()).isEqualByComparingTo("10.00");
		assertThat(request.transactionAmount()).isEqualByComparingTo("25.00");
		assertThat(request.isPartial()).isTrue();
		assertThat(request.currency()).isEqualTo("USD");
		assertThat(request.gatewayClientRef()).isEqualTo(t.getGatewayClientRef());
		assertThat(request.credentials()).contains(BANK_TOKEN);
		assertThat(request.toString()).doesNotContain(BANK_TOKEN);
		assertThat(refundStatusOf(first)).isEqualTo("COMPLETED");
		assertThat(refundStatusOf(second)).isEqualTo("COMPLETED");
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("25.00");
		assertThat(statusOf(t)).isEqualTo("APPROVED");
		assertThat(PAYPHONE.requests).as("the other provider's refunds never touch Payphone").isEmpty();
	}

	@Test
	void aRejectionOfTheSecondProviderIsFinalToo() {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, "10.00")).refund();
		bankPay.reversal = r -> ReversalResult.rejected();

		worker.runOnce();

		assertThat(failureCodeOf(refund)).isEqualTo("PROVIDER_REJECTED");
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("0.00");
	}
}
