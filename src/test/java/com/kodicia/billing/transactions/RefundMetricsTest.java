package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import com.kodicia.billing.transactions.service.RefundSettlement;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The refund metrics (T35a): {@code kodicia_refunds_total{status}} counts each settlement once (labels from the closed set
 * completed|failed, pre-registered at zero) and the reversal call reuses {@code kodicia_provider_calls_seconds} with operation
 * {@code reverse} and the existing bounded outcomes. Counters are compared as deltas: the registry is shared by the JVM.
 */
public class RefundMetricsTest extends RefundTestSupport {

	@Autowired
	MeterRegistry meters;
	@Autowired
	RefundSettlement settlement;

	private double refundsCounter(String status) {
		Counter c = meters.find("kodicia.refunds").tag("status", status).counter();
		assertThat(c).as("kodicia.refunds{status=" + status + "} is registered").isNotNull();
		return c.count();
	}

	private long reverseCalls(String outcome) {
		Timer t = meters.find("kodicia.provider.calls").tags("provider", "payphone", "operation", "reverse", "outcome", outcome)
				.timer();
		assertThat(t).as("the reverse timer for " + outcome + " is pre-registered").isNotNull();
		return t.count();
	}

	@Test
	void everySeriesIsPreRegisteredAtZeroBeforeAnyRefund() {
		assertThat(meters.find("kodicia.refunds").tag("status", "completed").counter()).isNotNull();
		assertThat(meters.find("kodicia.refunds").tag("status", "failed").counter()).isNotNull();
		for (String outcome : new String[] { "ok", "http_4xx", "http_5xx", "timeout", "rate_limited", "error" }) {
			assertThat(reverseCalls(outcome)).isGreaterThanOrEqualTo(0);
		}
		assertThat(Metrics.globalRegistry.find("kodicia.refunds").counters()).as("only the two closed statuses")
				.allSatisfy(c -> assertThat(c.getId().getTag("status")).isIn("completed", "failed"));
	}

	@Test
	void aCompletionCountsOnceAndARepeatedResultCountsNothing() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, null)).refund();
		settlement.markProcessing(refund.getId());
		double completed = refundsCounter("completed");
		double failed = refundsCounter("failed");

		assertThat(settlement.complete(refund.getId())).isTrue();
		assertThat(settlement.complete(refund.getId())).isFalse();
		assertThat(settlement.fail(refund.getId(), RefundFailureCode.PROVIDER_REJECTED, Source.WORKER)).isFalse();

		assertThat(refundsCounter("completed")).isEqualTo(completed + 1);
		assertThat(refundsCounter("failed")).isEqualTo(failed);
	}

	@Test
	void aFailureCountsOnTheFailedSeries() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, null)).refund();
		double completed = refundsCounter("completed");
		double failed = refundsCounter("failed");

		assertThat(settlement.fail(refund.getId(), RefundFailureCode.WINDOW_CLOSED, Source.SYSTEM)).isTrue();

		assertThat(refundsCounter("failed")).isEqualTo(failed + 1);
		assertThat(refundsCounter("completed")).isEqualTo(completed);
	}

	@Test
	void theProviderReversalIsTimedUnderTheExistingProviderCallsSeries() {
		Merchant m = payphoneMerchant();
		Transaction approvedOne = approved(m, "25.00");
		refunds.create(request(m, approvedOne, null));
		long ok = reverseCalls("ok");

		drain();

		assertThat(reverseCalls("ok")).isEqualTo(ok + 1);

		Merchant n = payphoneMerchant();
		refunds.create(request(n, approved(n, "10.00"), null));
		PAYPHONE.reverse = r -> new Reply(400, "{\"message\":\"x\",\"errorCode\":20}");
		long rejected = reverseCalls("http_4xx");

		drain();

		assertThat(reverseCalls("http_4xx")).isEqualTo(rejected + 1);
	}
}
