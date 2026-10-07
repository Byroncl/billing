package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.reports.domain.LimitsAlerts;
import com.kodicia.billing.reports.domain.LimitsUsage;
import com.kodicia.billing.reports.domain.PlatformOverview;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.service.PendingTransactionReconciler;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The counting rules of the status model, defined once as constants: "in-flight" is PENDING, QUEUED and
 * AWAITING_PAYMENT; monthly limits count in-flight + APPROVED (a canceled, expired, declined or failed payment frees its
 * quota); the reconciler and the admin "pending older than" consider every in-flight state.
 */
public class CountingRulesTest extends AdminReportsTestSupport {

	private static final Set<TransactionStatus> COUNTED = EnumSet.of(TransactionStatus.PENDING,
			TransactionStatus.QUEUED, TransactionStatus.AWAITING_PAYMENT, TransactionStatus.APPROVED);
	private static final Set<TransactionStatus> IN_FLIGHT = EnumSet.of(TransactionStatus.PENDING,
			TransactionStatus.QUEUED, TransactionStatus.AWAITING_PAYMENT);
	private static final Instant WHEN = NOW.minusSeconds(60);

	@Autowired
	PaymentService payments;
	@Autowired
	PendingTransactionReconciler reconciler;

	// ---------------- monthly limits ----------------

	@Test
	void theMonthlyCountLimitCountsInFlightAndApprovedOnly() {
		for (TransactionStatus status : TransactionStatus.values()) {
			Merchant m = merchant(com.kodicia.billing.apikeys.domain.ApiKeyScope.TRANSACTIONS_READ);
			setLimits(m, null, 1, null);
			seedTransaction(m, "x", "5.00", status, WHEN);
			Long tenantId = m.tenant().getId();
			if (COUNTED.contains(status)) {
				assertThatThrownBy(() -> enforcer().check(tenantId, BigDecimal.ONE)).as(status.name())
						.isInstanceOf(LimitExceededException.class).hasMessageContaining("monthlyTransactionCountLimit");
			}
			else {
				assertThatCode(() -> enforcer().check(tenantId, BigDecimal.ONE)).as(status.name())
						.doesNotThrowAnyException();
			}
		}
	}

	@Test
	void theMonthlyAmountLimitCountsInFlightAndApprovedOnly() {
		for (TransactionStatus status : TransactionStatus.values()) {
			Merchant m = merchant(com.kodicia.billing.apikeys.domain.ApiKeyScope.TRANSACTIONS_READ);
			setLimits(m, null, null, "10.00");
			seedTransaction(m, "x", "10.00", status, WHEN);
			Long tenantId = m.tenant().getId();
			if (COUNTED.contains(status)) {
				assertThatThrownBy(() -> enforcer().check(tenantId, new BigDecimal("0.01"))).as(status.name())
						.isInstanceOf(LimitExceededException.class)
						.hasMessageContaining("monthlyTransactionAmountLimit");
			}
			else {
				assertThatCode(() -> enforcer().check(tenantId, new BigDecimal("10.00"))).as(status.name())
						.doesNotThrowAnyException();
			}
		}
	}

	@Test
	void aCanceledOrExpiredPaymentFreesItsQuotaAndAnApprovedOneKeepsIt() {
		Merchant m = merchantWithAdapter();
		setLimits(m, null, 1, null);
		Long tenantId = m.tenant().getId();
		Transaction canceled = seedTransaction(m, "a", "5.00", TransactionStatus.AWAITING_PAYMENT, WHEN);
		assertThatThrownBy(() -> enforcer().check(tenantId, BigDecimal.ONE)).isInstanceOf(LimitExceededException.class);

		payments.applyResult(canceled.getId(), ChargeResult.canceled("c"));
		assertThatCode(() -> enforcer().check(tenantId, BigDecimal.ONE)).doesNotThrowAnyException();

		Transaction expiring = seedTransaction(m, "b", "5.00", TransactionStatus.AWAITING_PAYMENT, WHEN);
		assertThatThrownBy(() -> enforcer().check(tenantId, BigDecimal.ONE)).isInstanceOf(LimitExceededException.class);
		payments.expireIfInFlight(expiring.getId(), Source.WORKER);
		assertThatCode(() -> enforcer().check(tenantId, BigDecimal.ONE)).doesNotThrowAnyException();

		Transaction approving = seedTransaction(m, "c", "5.00", TransactionStatus.AWAITING_PAYMENT, WHEN);
		payments.applyResult(approving.getId(), ChargeResult.approved("ok"));
		assertThatThrownBy(() -> enforcer().check(tenantId, BigDecimal.ONE)).isInstanceOf(LimitExceededException.class);
	}

	@Test
	void theUsageReportsCountExactlyWhatTheEnforcerCounts() {
		Merchant m = merchant(com.kodicia.billing.apikeys.domain.ApiKeyScope.TRANSACTIONS_READ);
		setLimits(m, null, 100, "1000.00");
		for (TransactionStatus status : TransactionStatus.values()) {
			seedTransaction(m, "x-" + status, "10.00", status, WHEN);
		}
		Long tenantId = m.tenant().getId();

		assertThat(enforcer().usage(tenantId).count()).isEqualTo(COUNTED.size());
		assertThat(enforcer().usage(tenantId).amount()).isEqualByComparingTo("40.00");
		LimitsUsage usage = merchantService().limitsUsage(tenantId);
		assertThat(usage.monthlyCount().used()).isEqualTo(4);
		assertThat(usage.monthlyAmount().used()).isEqualByComparingTo("40.00");
		// The admin alerts use the same rule: 4 of 4 counted transactions is 100% of a limit of 4.
		setLimitsFor(m, 4);
		LimitsAlerts alerts = adminService().limitsAlerts(100, 50);
		assertThat(alerts.totalAlerts()).isEqualTo(1);
		assertThat(alerts.alerts().get(0).monthlyCount().used()).isEqualTo(4);
	}

	private void setLimitsFor(Merchant m, int count) {
		var l = limits.findByTenantId(m.tenant().getId()).orElseThrow();
		l.replace(null, count, null);
		limits.saveAndFlush(l);
	}

	// ---------------- reconciler ----------------

	@Test
	void theReconcilerConsidersEveryInFlightStateAndNeverChangesAStatusOrWritesAnEvent() {
		Merchant m = merchantWithAdapter();
		Instant old = Instant.now().minus(Duration.ofMinutes(30));
		for (TransactionStatus status : TransactionStatus.values()) {
			seedTransaction(m, "r-" + status, "5.00", status, old);
		}

		PendingTransactionReconciler.Result result = reconciler.reconcile();

		assertThat(result.created()).as("one charge job per in-flight transaction, none for final ones")
				.isEqualTo(IN_FLIGHT.size());
		assertThat(jdbc.queryForList("select t.status from outbox_jobs j join transactions t on t.id = j.aggregate_id "
				+ "where j.type = 'CHARGE'", String.class)).containsExactlyInAnyOrder("PENDING", "QUEUED",
						"AWAITING_PAYMENT");
		assertThat(jdbc.queryForList("select status from transactions where tenant_id = ?", String.class,
				m.tenant().getId())).containsExactlyInAnyOrderElementsOf(
						Arrays.stream(TransactionStatus.values()).map(Enum::name).toList());
		assertThat(jdbc.queryForObject("select count(*) from transaction_events", Long.class)).isZero();
	}

	// ---------------- admin overview ----------------

	@Test
	void theOverviewPendingOlderThanCountsEveryInFlightStateOnly() {
		Merchant m = merchantWithAdapter();
		Instant old = NOW.minus(Duration.ofMinutes(30));
		for (TransactionStatus status : TransactionStatus.values()) {
			seedTransaction(m, "o-" + status, "5.00", status, old);
		}
		// A young in-flight one is not stuck yet.
		seedTransaction(m, "young", "5.00", TransactionStatus.AWAITING_PAYMENT, NOW.minus(Duration.ofMinutes(2)));

		PlatformOverview overview = adminService().overview();

		assertThat(overview.pendingOlderThanMinutes()).isEqualTo(IN_FLIGHT.size());
	}
}
