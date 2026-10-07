package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.tenants.repository.TenantRepository.FlagCounts;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.DayRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.GatewayStatusRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.LimitUsageRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.StatusRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.TenantRankRow;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The cross-tenant aggregate queries: no tenant filter, GROUP BY in the database, half-open range. */
public class AdminReportsRepositoryTest extends AdminReportsTestSupport {

	static final long OFFSET = -5 * 3600;

	@Autowired
	TenantRepository tenantRepository;

	private static StatusRow of(List<StatusRow> rows, TransactionStatus s) {
		return rows.stream().filter(r -> r.status() == s).findFirst().orElseThrow();
	}

	@Test
	void totalsByStatusAcrossTenantsSumEveryTenantAndStayHalfOpen() {
		seedFebruary();
		List<StatusRow> rows = reportRepository.totalsByStatusAllTenants(FEB_FROM, FEB_TO);
		// merchant 3 approved (35.50) + other tenant 1000.00; the two rows outside the range are not counted.
		assertThat(of(rows, TransactionStatus.APPROVED).count()).isEqualTo(4);
		assertThat(of(rows, TransactionStatus.APPROVED).amount()).isEqualByComparingTo("1035.50");
		assertThat(of(rows, TransactionStatus.APPROVED).amount().scale()).isEqualTo(2);
		assertThat(of(rows, TransactionStatus.DECLINED).count()).isEqualTo(1);
		assertThat(of(rows, TransactionStatus.PENDING).amount()).isEqualByComparingTo("3.00");
		assertThat(of(rows, TransactionStatus.FAILED).count()).isEqualTo(1);
	}

	@Test
	void totalsByStatusAcrossTenantsEqualTheSumOfTheTenantScopedQueries() {
		Fixture f = seedFebruary();
		long sum = 0;
		for (Merchant m : List.of(f.m(), f.other())) {
			sum += reportRepository.totalsByStatus(m.tenant().getId(), FEB_FROM, FEB_TO).stream()
					.mapToLong(StatusRow::count).sum();
		}
		assertThat(reportRepository.totalsByStatusAllTenants(FEB_FROM, FEB_TO).stream().mapToLong(StatusRow::count).sum())
				.isEqualTo(sum);
	}

	@Test
	void totalsByGatewayAcrossTenantsGroupsByCodeAndStatus() {
		Fixture f = seedFebruary();
		List<GatewayStatusRow> rows = reportRepository.totalsByGatewayAndStatusAllTenants(FEB_FROM, FEB_TO);
		// Three distinct gateways: the merchant's two and the other tenant's own.
		assertThat(rows).extracting(GatewayStatusRow::gatewayCode).containsOnly(f.code1(), f.code2(), f.other().code());
		assertThat(rows).filteredOn(r -> r.gatewayCode().equals(f.other().code())).singleElement()
				.satisfies(r -> assertThat(r.amount()).isEqualByComparingTo("1000.00"));
		assertThat(rows).isSortedAccordingTo((a, b) -> a.gatewayCode().compareTo(b.gatewayCode()));
	}

	@Test
	void dailyTotalsAcrossTenantsBucketByGuayaquilDay() {
		seedFebruary();
		List<DayRow> rows = reportRepository.dailyTotalsAllTenants(FEB_FROM, FEB_TO, OFFSET);
		DayRow feb10 = rows.stream().filter(r -> r.localEpochDay() == LocalDate.parse("2026-02-10").toEpochDay())
				.findFirst().orElseThrow();
		// merchant: 2 approved + 1 declined(02:00Z of the 11th is Feb 10 21:00 local), other tenant: 1 approved.
		assertThat(feb10.count()).isEqualTo(4);
		assertThat(feb10.approvedCount()).isEqualTo(3);
		assertThat(feb10.approvedAmount()).isEqualByComparingTo("1015.50");
		assertThat(rows).extracting(DayRow::localEpochDay).isSorted();
	}

	@Test
	void rankTenantsOrdersByApprovedAmountThenNameAndOnlyTenantsWithRows() {
		Ranking r = seedRanking();
		List<TenantRankRow> rows = reportRepository.rankTenants(FEB_FROM, FEB_TO, 100);

		assertThat(rows).extracting(TenantRankRow::name).containsExactly("Gamma Co", "Alpha Co", "Beta Co", "Delta Co");
		TenantRankRow alpha = rows.get(1);
		assertThat(alpha.publicId()).isEqualTo(r.alpha().tenant().getPublicId());
		assertThat(alpha.slug()).isEqualTo(r.alpha().tenant().getSlug());
		assertThat(alpha.approved().count()).isEqualTo(2);
		assertThat(alpha.approved().amount()).isEqualByComparingTo("50.00");
		assertThat(alpha.approved().amount().scale()).isEqualTo(2);
		assertThat(alpha.declined().count()).isEqualTo(1);
		assertThat(alpha.declined().amount()).isEqualByComparingTo("5.00");
		assertThat(alpha.pending().count()).isZero();
		assertThat(alpha.pending().amount()).isEqualByComparingTo("0.00");
		assertThat(rows.get(2).failed().count()).isEqualTo(1);
		assertThat(rows.get(2).pending().amount()).isEqualByComparingTo("2.00");
	}

	@Test
	void rankTenantsAppliesTheLimitInTheDatabaseAfterOrdering() {
		seedRanking();
		assertThat(reportRepository.rankTenants(FEB_FROM, FEB_TO, 2)).extracting(TenantRankRow::name)
				.containsExactly("Gamma Co", "Alpha Co");
		assertThat(reportRepository.rankTenants(FEB_FROM, FEB_TO, 1)).hasSize(1);
	}

	@Test
	void rankTenantsBreaksFullTiesDeterministicallyAndRepeatably() {
		Merchant a = namedMerchant("Same Name");
		Merchant b = namedMerchant("Same Name");
		Instant in = Instant.parse("2026-02-10T15:00:00Z");
		seedTransaction(a, "a", "10.00", TransactionStatus.APPROVED, in);
		seedTransaction(b, "b", "10.00", TransactionStatus.APPROVED, in);
		List<TenantRankRow> first = reportRepository.rankTenants(FEB_FROM, FEB_TO, 10);
		List<TenantRankRow> second = reportRepository.rankTenants(FEB_FROM, FEB_TO, 10);
		assertThat(first).hasSize(2).isEqualTo(second);
		// Same name and amount: ordered by the internal id, i.e. creation order.
		assertThat(first.get(0).publicId()).isEqualTo(a.tenant().getPublicId());
	}

	@Test
	void limitUsageRowsAreFilteredByTheRoundedPercentBoundaryInTheDatabase() {
		Instant in = Instant.parse("2026-02-10T15:00:00Z");
		Merchant at80 = namedMerchant("At80");
		setLimits(at80, null, 10, null);
		seedMany(at80, "x", 8, "1.00", TransactionStatus.PENDING, in);
		Merchant at79 = namedMerchant("At79");
		setLimits(at79, null, 100, null);
		seedMany(at79, "x", 79, "1.00", TransactionStatus.APPROVED, in);
		Merchant amountRoundsUp = namedMerchant("RoundsUp");
		setLimits(amountRoundsUp, null, null, "10000.00"); // 7999.50 / 10000 = 79.995% -> 80.00
		seedTransaction(amountRoundsUp, "r", "7999.50", TransactionStatus.APPROVED, in);
		Merchant amountRoundsDown = namedMerchant("RoundsDown");
		setLimits(amountRoundsDown, null, null, "10000.00"); // 7999.49 -> 79.9949% -> 79.99
		seedTransaction(amountRoundsDown, "r", "7999.49", TransactionStatus.APPROVED, in);

		List<LimitUsageRow> rows = reportRepository.limitUsageAtOrAbove(FEB_FROM, FEB_TO, 80);
		assertThat(rows).extracting(LimitUsageRow::tenantName).containsExactlyInAnyOrder("At80", "RoundsUp");
		LimitUsageRow up = rows.stream().filter(r -> r.tenantName().equals("RoundsUp")).findFirst().orElseThrow();
		assertThat(up.countLimit()).isNull();
		assertThat(up.amountLimit()).isEqualByComparingTo("10000.00");
		assertThat(up.usedAmount()).isEqualByComparingTo("7999.50");
		assertThat(up.usedCount()).isEqualTo(1);
		assertThat(reportRepository.limitUsageAtOrAbove(FEB_FROM, FEB_TO, 79)).extracting(LimitUsageRow::tenantName)
				.contains("At79", "RoundsDown", "At80", "RoundsUp");
	}

	@Test
	void limitUsageCountsOnlyPendingAndApprovedInsideTheWindow() {
		Instant in = Instant.parse("2026-02-10T15:00:00Z");
		Merchant m = namedMerchant("Counted");
		setLimits(m, null, 4, null);
		seedTransaction(m, "p", "1.00", TransactionStatus.PENDING, in);
		seedTransaction(m, "a", "1.00", TransactionStatus.APPROVED, in);
		seedTransaction(m, "d", "1.00", TransactionStatus.DECLINED, in);
		seedTransaction(m, "f", "1.00", TransactionStatus.FAILED, in);
		seedTransaction(m, "before", "1.00", TransactionStatus.APPROVED, FEB_FROM.minusSeconds(1));
		seedTransaction(m, "after", "1.00", TransactionStatus.APPROVED, FEB_TO);
		LimitUsageRow row = reportRepository.limitUsageAtOrAbove(FEB_FROM, FEB_TO, 50).stream()
				.filter(r -> r.tenantName().equals("Counted")).findFirst().orElseThrow();
		assertThat(row.usedCount()).isEqualTo(2);
		assertThat(row.usedAmount()).isEqualByComparingTo("2.00");
	}

	@Test
	void limitUsageIgnoresTenantsWithoutAMonthlyLimitAndTenantsWithoutTransactions() {
		Instant in = Instant.parse("2026-02-10T15:00:00Z");
		Merchant onlyMax = namedMerchant("OnlyMax");
		setLimits(onlyMax, "50.00", null, null);
		seedTransaction(onlyMax, "a", "50.00", TransactionStatus.APPROVED, in);
		Merchant noLimits = namedMerchant("NoLimits");
		seedTransaction(noLimits, "a", "50.00", TransactionStatus.APPROVED, in);
		Merchant idle = namedMerchant("Idle");
		setLimits(idle, null, 5, "100.00");
		assertThat(reportRepository.limitUsageAtOrAbove(FEB_FROM, FEB_TO, 1)).extracting(LimitUsageRow::tenantName)
				.doesNotContain("OnlyMax", "NoLimits", "Idle");
	}

	@Test
	void countPendingCreatedBeforeUsesAStrictCutoffAndOnlyPending() {
		Merchant m = namedMerchant("Pend");
		Instant cutoff = Instant.parse("2026-02-15T11:50:00Z");
		long base = reportRepository.countPendingCreatedBefore(cutoff);
		seedTransaction(m, "old", "1.00", TransactionStatus.PENDING, cutoff.minusSeconds(1));
		seedTransaction(m, "edge", "1.00", TransactionStatus.PENDING, cutoff);
		seedTransaction(m, "approvedOld", "1.00", TransactionStatus.APPROVED, cutoff.minusSeconds(3600));
		assertThat(reportRepository.countPendingCreatedBefore(cutoff)).isEqualTo(base + 1);
	}

	@Test
	void tenantFlagCountsSplitActiveInactiveAndBlockedWithOneQuery() {
		FlagCounts before = tenantRepository.countFlags();
		namedMerchant("Plain");
		Merchant off = namedMerchant("Off");
		off.tenant().deactivate();
		Merchant blocked = namedMerchant("Blocked");
		blocked.tenant().block();
		Merchant both = namedMerchant("Both");
		both.tenant().deactivate();
		both.tenant().block();
		tenantRepository.saveAllAndFlush(List.of(off.tenant(), blocked.tenant(), both.tenant()));
		FlagCounts after = tenantRepository.countFlags();
		assertThat(after.total() - before.total()).isEqualTo(4);
		assertThat(after.active() - before.active()).isEqualTo(2);
		assertThat(after.inactive() - before.inactive()).isEqualTo(2);
		assertThat(after.blocked() - before.blocked()).isEqualTo(2);
	}
}
