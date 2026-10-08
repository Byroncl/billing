package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.reports.domain.Bucket;
import com.kodicia.billing.reports.domain.GatewaySummary;
import com.kodicia.billing.reports.domain.LimitsUsage;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.service.Granularity;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.reports.service.ReportsService;
import com.kodicia.billing.shared.InvalidQueryException;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionReportRepository;
import com.kodicia.billing.transactions.service.LimitsEnforcer;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

public class ReportsServiceTest extends ReportsTestSupport {

	// 2026-02-15 07:00 local: the current month is February.
	static final Instant NOW = Instant.parse("2026-02-15T12:00:00Z");

	@Autowired
	TransactionReportRepository reportRepository;
	@Autowired
	EntityManager em;

	private ReportsService service() {
		Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
		return new ReportsService(reportRepository, limits, new LimitsEnforcer(transactions, limits, clock), clock);
	}

	private static ReportRange feb() {
		return new ReportRange(FEB_FROM, FEB_TO);
	}

	private Statistics statistics() {
		Statistics s = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
		s.setStatisticsEnabled(true);
		return s;
	}

	@Test
	void summaryCountsAndSumsPerStatusAndComputesRatios() {
		Fixture f = seedFebruary();
		Summary s = service().summary(f.m().tenant().getId(), feb());

		assertThat(s.approved().count()).isEqualTo(3);
		assertThat(s.approved().amount()).isEqualByComparingTo("35.50");
		assertThat(s.declined().count()).isEqualTo(1);
		assertThat(s.declined().amount()).isEqualByComparingTo("7.00");
		assertThat(s.pending().count()).isEqualTo(1);
		assertThat(s.pending().amount()).isEqualByComparingTo("3.00");
		assertThat(s.failed().count()).isEqualTo(1);
		assertThat(s.failed().amount()).isEqualByComparingTo("2.00");
		assertThat(s.totalCount()).isEqualTo(6);
		assertThat(s.approvedAmount()).isEqualByComparingTo("35.50");
		// 3 approved / (3 approved + 1 declined + 1 failed); PENDING is not settled so it is excluded.
		assertThat(s.approvalRate()).isEqualByComparingTo("0.6000");
		assertThat(s.averageApprovedTicket()).isEqualByComparingTo("11.83");
		assertThat(s.averageApprovedTicket().scale()).isEqualTo(2);
		assertThat(s.approved().amount().scale()).isEqualTo(2);
	}

	@Test
	void summaryOfAnEmptyRangeHasZeroAmountsAndNullRatios() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Summary s = service().summary(m.tenant().getId(), feb());

		assertThat(s.totalCount()).isZero();
		for (var total : List.of(s.pending(), s.approved(), s.declined(), s.failed())) {
			assertThat(total.count()).isZero();
			assertThat(total.amount()).isEqualTo(new BigDecimal("0.00"));
		}
		assertThat(s.approvedAmount()).isEqualTo(new BigDecimal("0.00"));
		assertThat(s.approvalRate()).isNull();
		assertThat(s.averageApprovedTicket()).isNull();
	}

	@Test
	void onlyPendingRowsLeaveTheRateAndTicketNull() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		seedTransaction(m, "p", "4.00", TransactionStatus.PENDING, Instant.parse("2026-02-10T15:00:00Z"));
		Summary s = service().summary(m.tenant().getId(), feb());
		assertThat(s.totalCount()).isEqualTo(1);
		assertThat(s.approvalRate()).isNull();
		assertThat(s.averageApprovedTicket()).isNull();
	}

	@Test
	void onlyDeclinedGivesAZeroRateAndNoTicket() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		seedTransaction(m, "d", "4.00", TransactionStatus.DECLINED, Instant.parse("2026-02-10T15:00:00Z"));
		Summary s = service().summary(m.tenant().getId(), feb());
		assertThat(s.approvalRate()).isEqualByComparingTo("0");
		assertThat(s.averageApprovedTicket()).isNull();
	}

	@Test
	void summaryIsTenantScoped() {
		Fixture f = seedFebruary();
		Summary other = service().summary(f.other().tenant().getId(), feb());
		assertThat(other.totalCount()).isEqualTo(1);
		assertThat(other.approvedAmount()).isEqualByComparingTo("1000.00");
	}

	@Test
	void dayTimeseriesIsZeroFilledAndBucketedInGuayaquil() {
		Fixture f = seedFebruary();
		List<Bucket> buckets = service().timeseries(f.m().tenant().getId(), feb(), Granularity.DAY);

		assertThat(buckets).hasSize(28);
		assertThat(buckets.get(0).bucketStart()).isEqualTo(LocalDate.parse("2026-02-01"));
		assertThat(buckets.get(27).bucketStart()).isEqualTo(LocalDate.parse("2026-02-28"));
		Bucket feb10 = buckets.get(9);
		assertThat(feb10.bucketStart()).isEqualTo(LocalDate.parse("2026-02-10"));
		assertThat(feb10.count()).isEqualTo(3);
		assertThat(feb10.approvedCount()).isEqualTo(2);
		assertThat(feb10.approvedAmount()).isEqualByComparingTo("15.50");
		// 2026-03-01T03:30Z is Feb 28 locally.
		assertThat(buckets.get(27).count()).isEqualTo(1);
		assertThat(buckets.get(27).approvedAmount()).isEqualByComparingTo("20.00");
		// A day without data is present with zeros (scale 2).
		Bucket empty = buckets.get(4);
		assertThat(empty.count()).isZero();
		assertThat(empty.approvedCount()).isZero();
		assertThat(empty.approvedAmount()).isEqualTo(new BigDecimal("0.00"));
		assertThat(buckets.stream().mapToLong(Bucket::count).sum()).isEqualTo(6);
	}

	@Test
	void partialRangesGetPartialFirstAndLastBuckets() {
		Fixture f = seedFebruary();
		// Feb 10 10:30 local to Feb 11 06:00 local: only a2, d1 and p1 fall inside.
		ReportRange r = new ReportRange(Instant.parse("2026-02-10T15:30:00Z"), Instant.parse("2026-02-11T11:00:00Z"));
		List<Bucket> buckets = service().timeseries(f.m().tenant().getId(), r, Granularity.DAY);
		assertThat(buckets).extracting(Bucket::bucketStart).containsExactly(LocalDate.parse("2026-02-10"),
				LocalDate.parse("2026-02-11"));
		assertThat(buckets.get(0).count()).isEqualTo(2); // a2 and d1
		assertThat(buckets.get(1).count()).isEqualTo(1); // p1
	}

	@Test
	void monthTimeseriesGroupsByGuayaquilMonthIncludingEmptyOnes() {
		Fixture f = seedFebruary();
		ReportRange r = new ReportRange(Instant.parse("2026-01-15T05:00:00Z"), Instant.parse("2026-03-15T05:00:00Z"));
		List<Bucket> buckets = service().timeseries(f.m().tenant().getId(), r, Granularity.MONTH);

		assertThat(buckets).extracting(Bucket::bucketStart).containsExactly(LocalDate.parse("2026-01-01"),
				LocalDate.parse("2026-02-01"), LocalDate.parse("2026-03-01"));
		// out2 (one second before Feb 1 local midnight) belongs to January; out1 (Mar 1 00:00 local) to March.
		assertThat(buckets.get(0).count()).isEqualTo(1);
		assertThat(buckets.get(0).approvedAmount()).isEqualByComparingTo("98.00");
		assertThat(buckets.get(1).count()).isEqualTo(6);
		assertThat(buckets.get(1).approvedCount()).isEqualTo(3);
		assertThat(buckets.get(1).approvedAmount()).isEqualByComparingTo("35.50");
		assertThat(buckets.get(2).count()).isEqualTo(1);
		assertThat(buckets.get(2).approvedAmount()).isEqualByComparingTo("99.00");
	}

	@Test
	void monthBucketsWithNoDataAreZeroFilled() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		ReportRange r = new ReportRange(Instant.parse("2026-01-15T05:00:00Z"), Instant.parse("2026-03-15T05:00:00Z"));
		List<Bucket> buckets = service().timeseries(m.tenant().getId(), r, Granularity.MONTH);
		assertThat(buckets).hasSize(3).allSatisfy(b -> {
			assertThat(b.count()).isZero();
			assertThat(b.approvedAmount()).isEqualTo(new BigDecimal("0.00"));
		});
	}

	@Test
	void timeseriesIsCappedAt366Buckets() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Instant localMidnight = Instant.parse("2026-01-01T05:00:00Z");
		assertThat(service().timeseries(m.tenant().getId(),
				new ReportRange(localMidnight, localMidnight.plus(Duration.ofDays(366))), Granularity.DAY))
				.hasSize(366);
		// 366 days starting at noon touch 367 local dates.
		Instant noon = Instant.parse("2026-01-01T17:00:00Z");
		assertThatThrownBy(() -> service().timeseries(m.tenant().getId(),
				new ReportRange(noon, noon.plus(Duration.ofDays(366))), Granularity.DAY))
				.isInstanceOf(InvalidQueryException.class).hasMessageContaining("366");
	}

	@Test
	void byGatewayGroupsOnlyTheTenantsGateways() {
		Fixture f = seedFebruary();
		List<GatewaySummary> rows = service().byGateway(f.m().tenant().getId(), feb());

		assertThat(rows).extracting(GatewaySummary::gatewayCode).containsExactlyInAnyOrder(f.code1(), f.code2())
				.isSorted();
		Summary one = rows.stream().filter(r -> r.gatewayCode().equals(f.code1())).findFirst().orElseThrow()
				.summary();
		assertThat(one.totalCount()).isEqualTo(4);
		assertThat(one.approved().count()).isEqualTo(2);
		assertThat(one.approvedAmount()).isEqualByComparingTo("15.50");
		assertThat(one.approvalRate()).isEqualByComparingTo("0.6667");
		assertThat(one.averageApprovedTicket()).isEqualByComparingTo("7.75");
		Summary two = rows.stream().filter(r -> r.gatewayCode().equals(f.code2())).findFirst().orElseThrow()
				.summary();
		assertThat(two.totalCount()).isEqualTo(2);
		assertThat(two.failed().amount()).isEqualByComparingTo("2.00");
		assertThat(two.approvalRate()).isEqualByComparingTo("0.5");
		assertThat(two.averageApprovedTicket()).isEqualByComparingTo("20.00");
		assertThat(service().byGateway(f.other().tenant().getId(), feb())).singleElement()
				.satisfies(r -> assertThat(r.gatewayCode()).isEqualTo(f.other().code()));
	}

	@Test
	void byGatewayOfAnEmptyRangeIsEmpty() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		assertThat(service().byGateway(m.tenant().getId(), feb())).isEmpty();
	}

	@Test
	void limitsUsageCountsPendingAndApprovedOfTheGuayaquilMonth() {
		Fixture f = seedFebruary();
		setLimits(f.m(), "50.00", 10, "200.00");
		LimitsUsage u = service().limitsUsage(f.m().tenant().getId());

		assertThat(u.periodStart()).isEqualTo(FEB_FROM);
		assertThat(u.periodEnd()).isEqualTo(FEB_TO);
		assertThat(u.maxTransactionAmount()).isEqualByComparingTo("50.00");
		// PENDING 3.00 + APPROVED 10.00, 5.50 and 20.00 (the Mar 1 03:30Z one is still February); DECLINED, FAILED
		// and the two rows outside the month do not count.
		assertThat(u.monthlyCount().limit()).isEqualTo(10);
		assertThat(u.monthlyCount().used()).isEqualTo(4);
		assertThat(u.monthlyCount().remaining()).isEqualTo(6);
		assertThat(u.monthlyCount().percentUsed()).isEqualByComparingTo("40.00");
		assertThat(u.monthlyAmount().limit()).isEqualByComparingTo("200.00");
		assertThat(u.monthlyAmount().used()).isEqualByComparingTo("38.50");
		assertThat(u.monthlyAmount().remaining()).isEqualByComparingTo("161.50");
		assertThat(u.monthlyAmount().percentUsed()).isEqualByComparingTo("19.25");
	}

	@Test
	void limitsUsageWithoutConfiguredLimitsStillReportsUsage() {
		Fixture f = seedFebruary();
		LimitsUsage none = service().limitsUsage(f.m().tenant().getId());
		assertThat(none.maxTransactionAmount()).isNull();
		assertThat(none.monthlyCount().limit()).isNull();
		assertThat(none.monthlyCount().used()).isEqualTo(4);
		assertThat(none.monthlyCount().remaining()).isNull();
		assertThat(none.monthlyCount().percentUsed()).isNull();
		assertThat(none.monthlyAmount().limit()).isNull();
		assertThat(none.monthlyAmount().used()).isEqualByComparingTo("38.50");
		assertThat(none.monthlyAmount().remaining()).isNull();
		assertThat(none.monthlyAmount().percentUsed()).isNull();

		setLimits(f.m(), null, 8, null); // only the count limit is configured
		LimitsUsage some = service().limitsUsage(f.m().tenant().getId());
		assertThat(some.monthlyCount().limit()).isEqualTo(8);
		assertThat(some.monthlyAmount().limit()).isNull();
		assertThat(some.monthlyAmount().percentUsed()).isNull();
	}

	@Test
	void limitsUsageClampsRemainingAtZeroWhenOverTheLimit() {
		Fixture f = seedFebruary();
		setLimits(f.m(), null, 3, "30.80"); // used: 4 / 38.50 (e.g. the limit was lowered after the fact)
		LimitsUsage u = service().limitsUsage(f.m().tenant().getId());
		assertThat(u.monthlyCount().remaining()).isZero();
		assertThat(u.monthlyCount().percentUsed()).isEqualByComparingTo("133.33");
		assertThat(u.monthlyAmount().remaining()).isEqualByComparingTo("0.00");
		assertThat(u.monthlyAmount().percentUsed()).isEqualByComparingTo("125.00");
	}

	@Test
	void limitsUsageAgreesWithLimitsEnforcer() {
		Fixture f = seedFebruary();
		Long tenantId = f.m().tenant().getId();
		Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
		LimitsEnforcer enforcer = new LimitsEnforcer(transactions, limits, clock);

		LimitsEnforcer.Usage usage = enforcer.usage(tenantId);
		LimitsUsage report = service().limitsUsage(tenantId);
		assertThat(usage.count()).isEqualTo(report.monthlyCount().used());
		assertThat(usage.amount()).isEqualByComparingTo(report.monthlyAmount().used());

		// With the count limit equal to the reported usage, the enforcer rejects exactly the next charge.
		setLimits(f.m(), null, (int) report.monthlyCount().used(), null);
		assertThatThrownBy(() -> enforcer.check(tenantId, new BigDecimal("1.00")))
				.isInstanceOf(LimitExceededException.class).hasMessageContaining("monthlyTransactionCountLimit");
		assertThat(service().limitsUsage(tenantId).monthlyCount().remaining()).isZero();
		// With one more slot the enforcer accepts it, and the report says one is left.
		Merchant m2 = merchant(ApiKeyScope.TRANSACTIONS_READ);
		seedTransaction(m2, "x", "5.00", TransactionStatus.APPROVED, Instant.parse("2026-02-10T15:00:00Z"));
		setLimits(m2, null, 2, "10.00");
		assertThatCode(() -> enforcer.check(m2.tenant().getId(), new BigDecimal("5.00"))).doesNotThrowAnyException();
		assertThat(service().limitsUsage(m2.tenant().getId()).monthlyCount().remaining()).isEqualTo(1);
		assertThatThrownBy(() -> enforcer.check(m2.tenant().getId(), new BigDecimal("5.01")))
				.isInstanceOf(LimitExceededException.class).hasMessageContaining("monthlyTransactionAmountLimit");
		assertThat(service().limitsUsage(m2.tenant().getId()).monthlyAmount().remaining())
				.isEqualByComparingTo("5.00");
	}

	@Test
	void reportsAggregateInTheDatabaseWithOneStatementAndNoEntityLoads() {
		Fixture f = seedFebruary();
		em.clear();
		Statistics stats = statistics();
		Long tenantId = f.m().tenant().getId();

		stats.clear();
		service().summary(tenantId, feb());
		assertThat(stats.getPrepareStatementCount()).as("summary").isEqualTo(1);
		assertThat(stats.getEntityLoadCount()).isZero();

		stats.clear();
		service().timeseries(tenantId, feb(), Granularity.DAY);
		assertThat(stats.getPrepareStatementCount()).as("timeseries day").isEqualTo(1);

		stats.clear();
		service().timeseries(tenantId, new ReportRange(Instant.parse("2026-01-15T05:00:00Z"),
				Instant.parse("2026-03-15T05:00:00Z")), Granularity.MONTH);
		assertThat(stats.getPrepareStatementCount()).as("timeseries month").isEqualTo(1);

		stats.clear();
		service().byGateway(tenantId, feb());
		assertThat(stats.getPrepareStatementCount()).as("by-gateway").isEqualTo(1);
		assertThat(stats.getEntityLoadCount()).isZero();

		setLimits(f.m(), "50.00", 10, "200.00");
		em.clear();
		stats.clear();
		service().limitsUsage(tenantId);
		// limits row + ONE usage statement (count, net amount and refunded amount together): constant, independent of the number of transactions.
		assertThat(stats.getPrepareStatementCount()).as("limits-usage").isLessThanOrEqualTo(3);
	}
}
