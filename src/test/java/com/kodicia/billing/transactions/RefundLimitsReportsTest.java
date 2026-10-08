package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.reports.domain.LimitsAlerts;
import com.kodicia.billing.reports.domain.LimitsUsage;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.service.AdminReportsService;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.reports.service.ReportsService;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.service.LimitsEnforcer;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Refunds and the monthly limits and reports (T35a). Product decision (a default the user can change): a COMPLETED refund gives
 * its amount back to the monthly AMOUNT usage but NOT the monthly COUNT. The month of a refund is the month of the ORIGINAL
 * transaction: usage is computed per transaction (amount minus refunded amount) in the month the transaction was created, so a
 * refund never moves money between months. Everything goes through the single usage computation of {@link LimitsEnforcer}, which
 * the merchant limits report, the admin alerts and the summaries share.
 */
public class RefundLimitsReportsTest extends RefundTestSupport {

	/** The clock sits at 2026-03-10 10:00 Guayaquil: March 2026 is the current month. */
	static final Instant MARCH_START = Instant.parse("2026-03-01T05:00:00Z");
	static final Instant APRIL_START = Instant.parse("2026-04-01T05:00:00Z");

	@Autowired
	LimitsEnforcer enforcer;
	@Autowired
	ReportsService reports;
	@Autowired
	AdminReportsService adminReports;

	private Merchant bank() {
		return bankPayMerchant();
	}

	/** Requests a refund and lets the job complete it. */
	private void refundAndComplete(Merchant m, Transaction t, String amount) {
		refunds.create(request(m, t, amount));
		drain();
	}

	@Test
	void aMerchantWithoutRefundsSeesTheSameFiguresAsBeforePlusAZeroRefundedField() {
		Merchant m = bank();
		approved(m, "40.00");
		approved(m, "10.00");

		LimitsEnforcer.Usage usage = enforcer.usage(m.tenant().getId());

		assertThat(usage.count()).isEqualTo(2);
		assertThat(usage.amount()).isEqualByComparingTo("50.00");
		assertThat(usage.refunded()).isEqualByComparingTo("0.00");
	}

	@Test
	void aCompletedRefundGivesBackTheAmountButNotTheCount() {
		Merchant m = bank();
		Transaction t = approved(m, "40.00");
		approved(m, "10.00");

		refundAndComplete(m, t, "15.00");

		LimitsEnforcer.Usage usage = enforcer.usage(m.tenant().getId());
		assertThat(usage.count()).as("the count is not given back").isEqualTo(2);
		assertThat(usage.amount()).as("net of the refund").isEqualByComparingTo("35.00");
		assertThat(usage.refunded()).isEqualByComparingTo("15.00");
	}

	@Test
	void aRefundStillInFlightChangesNothing() {
		Merchant m = bank();
		Transaction t = approved(m, "40.00");
		refunds.create(request(m, t, "15.00"));

		assertThat(enforcer.usage(m.tenant().getId()).amount()).isEqualByComparingTo("40.00");
		assertThat(enforcer.usage(m.tenant().getId()).refunded()).isEqualByComparingTo("0.00");
	}

	@Test
	void theLimitCheckUsesTheNetAmountAndTheUnchangedCount() {
		Merchant m = bank();
		setLimits(m, null, 2, "100.00");
		Transaction t = approved(m, "60.00");
		approved(m, "40.00");
		refundAndComplete(m, t, "50.00");

		// Count: 2 of 2 used and not given back, so even a tiny new payment is refused on the count.
		assertThatThrownBy(() -> enforcer.check(m.tenant().getId(), new BigDecimal("1.00")))
				.isInstanceOf(LimitExceededException.class).hasMessageContaining("monthlyTransactionCountLimit");

		// Amount: 100 - 50 refunded = 50 used. Lift the count limit and the amount that fits is exactly 50.
		limits.findByTenantId(m.tenant().getId()).orElseThrow().replace(null, null, new BigDecimal("100.00"));
		limits.flush();
		enforcer.check(m.tenant().getId(), new BigDecimal("50.00"));
		assertThatThrownBy(() -> enforcer.check(m.tenant().getId(), new BigDecimal("50.01")))
				.isInstanceOf(LimitExceededException.class).hasMessageContaining("monthlyTransactionAmountLimit");
	}

	@Test
	void theMerchantLimitsReportShowsTheNetUsedAndTheSeparateRefundedField() throws Exception {
		Merchant m = bank();
		setLimits(m, null, 10, "100.00");
		Transaction t = approved(m, "60.00");
		refundAndComplete(m, t, "20.00");

		LimitsUsage usage = reports.limitsUsage(m.tenant().getId());
		assertThat(usage.monthlyAmount().used()).isEqualByComparingTo("40.00");
		assertThat(usage.monthlyAmount().refunded()).isEqualByComparingTo("20.00");
		assertThat(usage.monthlyAmount().remaining()).isEqualByComparingTo("60.00");
		assertThat(usage.monthlyAmount().percentUsed()).isEqualByComparingTo("40.00");
		assertThat(usage.monthlyCount().used()).isEqualTo(1);

		Merchant reader = siblingKey(m, ApiKeyScope.TRANSACTIONS_READ);
		mvc.perform(get("/api/v1/merchant/reports/limits-usage").header(KEY_HEADER, reader.apiKey()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.monthlyAmount.used").value(40.0))
				.andExpect(jsonPath("$.monthlyAmount.refunded").value(20.0))
				.andExpect(jsonPath("$.monthlyCount.used").value(1));
	}

	@Test
	void theAdminAlertsUseTheSameNetFigure() {
		Merchant m = bank();
		setLimits(m, null, null, "100.00");
		Transaction t = approved(m, "90.00");

		LimitsAlerts before = adminReports.limitsAlerts(80, 50);
		assertThat(before.alerts()).anyMatch(a -> a.tenantPublicId().equals(m.tenant().getPublicId()));

		refundAndComplete(m, t, "50.00");

		LimitsAlerts after = adminReports.limitsAlerts(80, 50);
		assertThat(after.alerts()).noneMatch(a -> a.tenantPublicId().equals(m.tenant().getPublicId()));
		LimitsAlerts low = adminReports.limitsAlerts(40, 50);
		var alert = low.alerts().stream().filter(a -> a.tenantPublicId().equals(m.tenant().getPublicId())).findFirst()
				.orElseThrow();
		assertThat(alert.monthlyAmount().used()).isEqualByComparingTo("40.00");
		assertThat(alert.monthlyAmount().refunded()).isEqualByComparingTo("50.00");
	}

	// ---------------- the month of a refund ----------------

	@Test
	void aRefundBelongsToTheMonthOfTheOriginalTransactionNotOfTheRefund() {
		Merchant m = bank();
		// Created 2026-02-28 23:59:59 Guayaquil (February) and 2026-03-01 00:00:00 Guayaquil (March), one second apart across the line.
		Transaction february = approved(m, "30.00", MARCH_START.minusSeconds(1).plusSeconds(60));
		Transaction march = approved(m, "20.00", MARCH_START.plusSeconds(60));
		assertThat(february.getCreatedAt()).isEqualTo(MARCH_START.minusSeconds(1));
		assertThat(march.getCreatedAt()).isEqualTo(MARCH_START);

		// Refunded in March (the clock is 2026-03-10): the February payment's refund must not touch March's usage.
		refundAndComplete(m, february, "30.00");

		LimitsEnforcer.Usage usage = enforcer.usage(m.tenant().getId());
		assertThat(usage.count()).isEqualTo(1);
		assertThat(usage.amount()).isEqualByComparingTo("20.00");
		assertThat(usage.refunded()).isEqualByComparingTo("0.00");

		refundAndComplete(m, march, "20.00");
		usage = enforcer.usage(m.tenant().getId());
		assertThat(usage.count()).as("count not given back").isEqualTo(1);
		assertThat(usage.amount()).isEqualByComparingTo("0.00");
		assertThat(usage.refunded()).isEqualByComparingTo("20.00");

		// A March payment refunded in April: April's usage sees nothing of it, March's report keeps the refunded amount.
		clock.set(APRIL_START.plusSeconds(3600));
		Transaction lateMarch = approved(m, "8.00", MARCH_START.plusSeconds(86_400));
		refundAndComplete(m, lateMarch, "8.00");
		assertThat(enforcer.usage(m.tenant().getId()).refunded()).isEqualByComparingTo("0.00");
		assertThat(enforcer.usage(m.tenant().getId()).amount()).isEqualByComparingTo("0.00");
		ReportRange march2026 = reports.range(MARCH_START, APRIL_START);
		assertThat(reports.summary(m.tenant().getId(), march2026).refundedAmount()).isEqualByComparingTo("28.00");
	}

	// ---------------- summaries ----------------

	@Test
	void theSummaryGainsRefundedAmountAndKeepsTheGrossApprovedFigures() {
		Merchant m = bank();
		Transaction t = approved(m, "40.00");
		approved(m, "10.00");
		refundAndComplete(m, t, "15.00");
		ReportRange march = reports.range(MARCH_START, APRIL_START);

		Summary summary = reports.summary(m.tenant().getId(), march);

		assertThat(summary.approved().count()).isEqualTo(2);
		assertThat(summary.approvedAmount()).as("gross, unchanged").isEqualByComparingTo("50.00");
		assertThat(summary.refundedAmount()).isEqualByComparingTo("15.00");
		assertThat(reports.byGateway(m.tenant().getId(), march)).singleElement()
				.satisfies(g -> assertThat(g.summary().refundedAmount()).isEqualByComparingTo("15.00"));
		assertThat(adminReports.summary(m.tenant().getPublicId(), march).refundedAmount()).isEqualByComparingTo("15.00");
		assertThat(adminReports.byGateway(m.tenant().getPublicId(), march)).singleElement()
				.satisfies(g -> assertThat(g.summary().refundedAmount()).isEqualByComparingTo("15.00"));
		assertThat(adminReports.byTenant(march, 100)).filteredOn(r -> r.tenantPublicId().equals(m.tenant().getPublicId()))
				.singleElement().satisfies(r -> assertThat(r.summary().refundedAmount()).isEqualByComparingTo("15.00"));
		assertThat(adminReports.summary(null, march).refundedAmount()).isGreaterThanOrEqualTo(new BigDecimal("15.00"));
		assertThat(adminReports.byGateway(null, march)).anySatisfy(
				g -> assertThat(g.summary().refundedAmount()).isGreaterThanOrEqualTo(new BigDecimal("15.00")));
	}

	@Test
	void aTenantWithoutRefundsGetsZeroRefundedAndUnchangedSummaryFigures() {
		Merchant m = bank();
		approved(m, "40.00");

		Summary summary = reports.summary(m.tenant().getId(), reports.range(MARCH_START, APRIL_START));

		assertThat(summary.approvedAmount()).isEqualByComparingTo("40.00");
		assertThat(summary.refundedAmount()).isEqualByComparingTo("0.00");
	}
}
