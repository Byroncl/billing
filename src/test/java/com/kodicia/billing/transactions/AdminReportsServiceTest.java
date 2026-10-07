package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.reports.domain.Bucket;
import com.kodicia.billing.reports.domain.GatewaySummary;
import com.kodicia.billing.reports.domain.LimitsAlerts;
import com.kodicia.billing.reports.domain.PlatformOverview;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.domain.TenantLimitsAlert;
import com.kodicia.billing.reports.domain.TenantSummary;
import com.kodicia.billing.reports.service.AdminReportsService;
import com.kodicia.billing.reports.service.Granularity;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.shared.InvalidQueryException;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.LimitsEnforcer;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;

public class AdminReportsServiceTest extends AdminReportsTestSupport {

	private static ReportRange feb() {
		return new ReportRange(FEB_FROM, FEB_TO);
	}

	private static UUID pid(Merchant m) {
		return m.tenant().getPublicId();
	}

	private List<Tenant> allTenants() {
		return tenants.findAll();
	}

	// ---------------- range ----------------

	@Test
	void rangeUsesTheSameDefaultsAndRulesAsTheMerchantReports() {
		AdminReportsService service = adminService();
		assertThat(service.range(null, null)).isEqualTo(feb());
		assertThat(service.range(Instant.parse("2026-02-10T05:00:00Z"), null).to()).isEqualTo(FEB_TO);
		assertThatThrownBy(() -> service.range(FEB_TO, FEB_FROM)).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> service.range(FEB_FROM, FEB_FROM.plusSeconds(367L * 86_400)))
				.isInstanceOf(InvalidQueryException.class);
	}

	// ---------------- summary ----------------

	@Test
	void platformSummaryEqualsTheSumOfEveryTenantsMerchantSummary() {
		seedFebruary();
		seedRanking();
		Summary platform = adminService().summary(null, feb());

		long pending = 0, approved = 0, declined = 0, failed = 0, total = 0;
		BigDecimal pendingAmt = new BigDecimal("0.00"), approvedAmt = pendingAmt, declinedAmt = pendingAmt,
				failedAmt = pendingAmt;
		for (Tenant t : allTenants()) {
			Summary s = merchantService().summary(t.getId(), feb());
			pending += s.pending().count();
			approved += s.approved().count();
			declined += s.declined().count();
			failed += s.failed().count();
			total += s.totalCount();
			pendingAmt = pendingAmt.add(s.pending().amount());
			approvedAmt = approvedAmt.add(s.approved().amount());
			declinedAmt = declinedAmt.add(s.declined().amount());
			failedAmt = failedAmt.add(s.failed().amount());
		}
		assertThat(platform.pending().count()).isEqualTo(pending);
		assertThat(platform.approved().count()).isEqualTo(approved);
		assertThat(platform.declined().count()).isEqualTo(declined);
		assertThat(platform.failed().count()).isEqualTo(failed);
		assertThat(platform.totalCount()).isEqualTo(total).isGreaterThan(10);
		assertThat(platform.pending().amount()).isEqualTo(pendingAmt);
		assertThat(platform.approved().amount()).isEqualTo(approvedAmt);
		assertThat(platform.declined().amount()).isEqualTo(declinedAmt);
		assertThat(platform.failed().amount()).isEqualTo(failedAmt);
		assertThat(platform.approvedAmount()).isEqualTo(approvedAmt);
		assertThat(platform.approvedAmount().scale()).isEqualTo(2);
	}

	@Test
	void summaryFilteredByTenantEqualsThatTenantsMerchantSummaryAndLeaksNothing() {
		Fixture f = seedFebruary();
		seedRanking();
		AdminReportsService admin = adminService();
		for (Merchant m : List.of(f.m(), f.other())) {
			assertThat(admin.summary(pid(m), feb())).isEqualTo(merchantService().summary(m.tenant().getId(), feb()));
		}
		assertThat(admin.summary(pid(f.other()), feb()).totalCount()).isEqualTo(1);
		assertThat(admin.summary(pid(f.other()), feb()).approvedAmount()).isEqualByComparingTo("1000.00");
	}

	@Test
	void summaryOfATenantWithoutDataIsZerosAndNullRatios() {
		Merchant idle = namedMerchant("Idle");
		Summary s = adminService().summary(pid(idle), feb());
		assertThat(s.totalCount()).isZero();
		assertThat(s.approvalRate()).isNull();
		assertThat(s.averageApprovedTicket()).isNull();
		assertThat(s.approvedAmount()).isEqualTo(new BigDecimal("0.00"));
	}

	@Test
	void anUnknownTenantPublicIdIsNotFoundForEveryFilteredReport() {
		AdminReportsService admin = adminService();
		UUID unknown = UUID.randomUUID();
		assertThatThrownBy(() -> admin.summary(unknown, feb())).isInstanceOf(TenantNotFoundException.class);
		assertThatThrownBy(() -> admin.timeseries(unknown, feb(), Granularity.DAY))
				.isInstanceOf(TenantNotFoundException.class);
		assertThatThrownBy(() -> admin.byGateway(unknown, feb())).isInstanceOf(TenantNotFoundException.class);
	}

	// ---------------- timeseries ----------------

	@Test
	void platformTimeseriesIsTheBucketWiseSumOfTheTenantsAcrossAGuayaquilMonthBoundary() {
		Fixture f = seedFebruary();
		ReportRange wide = new ReportRange(Instant.parse("2026-01-15T05:00:00Z"), Instant.parse("2026-03-15T05:00:00Z"));
		for (Granularity g : Granularity.values()) {
			List<Bucket> platform = adminService().timeseries(null, wide, g);
			List<Bucket> a = merchantService().timeseries(f.m().tenant().getId(), wide, g);
			List<Bucket> b = merchantService().timeseries(f.other().tenant().getId(), wide, g);
			assertThat(platform).hasSameSizeAs(a);
			for (int i = 0; i < platform.size(); i++) {
				assertThat(platform.get(i).bucketStart()).isEqualTo(a.get(i).bucketStart());
				assertThat(platform.get(i).count()).as(g + " " + i).isEqualTo(a.get(i).count() + b.get(i).count());
				assertThat(platform.get(i).approvedCount()).isEqualTo(a.get(i).approvedCount() + b.get(i).approvedCount());
				assertThat(platform.get(i).approvedAmount())
						.isEqualTo(a.get(i).approvedAmount().add(b.get(i).approvedAmount()));
			}
		}
		// The 98.00 of Jan 31 (local) and the 99.00 of Mar 1 (local) land in their own month buckets.
		List<Bucket> months = adminService().timeseries(null, wide, Granularity.MONTH);
		assertThat(months.get(0).approvedAmount()).isEqualByComparingTo("98.00");
		assertThat(months.get(2).approvedAmount()).isEqualByComparingTo("99.00");
		assertThat(months.get(1).approvedAmount()).isEqualByComparingTo("1035.50");
	}

	@Test
	void timeseriesFilteredByTenantEqualsTheMerchantTimeseries() {
		Fixture f = seedFebruary();
		for (Granularity g : Granularity.values()) {
			assertThat(adminService().timeseries(pid(f.m()), feb(), g))
					.isEqualTo(merchantService().timeseries(f.m().tenant().getId(), feb(), g));
		}
		assertThat(adminService().timeseries(pid(f.other()), feb(), Granularity.DAY).get(27).count()).isZero();
	}

	// ---------------- by gateway ----------------

	@Test
	void byGatewayPlatformWideSumsTenantsThatShareAGatewayCodeAndFilteredEqualsMerchant() {
		Fixture f = seedFebruary();
		// Both tenants enable the SAME catalog gateway: one entry for the code with both tenants' figures.
		Merchant sharer = namedMerchant("Sharer");
		seedTransaction(sharer.tenant(), enable(sharer.tenant(), f.m().gateway()), "sh1", "4.00",
				TransactionStatus.APPROVED, Instant.parse("2026-02-10T15:00:00Z"));

		List<GatewaySummary> platform = adminService().byGateway(null, feb());
		GatewaySummary shared = platform.stream().filter(g -> g.gatewayCode().equals(f.code1())).findFirst().orElseThrow();
		assertThat(shared.summary().totalCount()).isEqualTo(5); // 4 of the merchant + 1 of the sharer
		assertThat(shared.summary().approved().amount()).isEqualByComparingTo("19.50");
		assertThat(platform).extracting(GatewaySummary::gatewayCode).isSorted();

		assertThat(adminService().byGateway(pid(f.m()), feb()))
				.isEqualTo(merchantService().byGateway(f.m().tenant().getId(), feb()));
	}

	// ---------------- by tenant ----------------

	@Test
	void byTenantRanksByApprovedAmountThenNameAndBuildsTheSummaries() {
		Ranking r = seedRanking();
		List<TenantSummary> ranking = adminService().byTenant(feb(), 10);
		assertThat(ranking).extracting(TenantSummary::tenantName)
				.containsExactly("Gamma Co", "Alpha Co", "Beta Co", "Delta Co");
		TenantSummary beta = ranking.get(2);
		assertThat(beta.tenantPublicId()).isEqualTo(pid(r.beta()));
		assertThat(beta.tenantSlug()).isEqualTo(r.beta().tenant().getSlug());
		Summary s = beta.summary();
		assertThat(s.approved().count()).isEqualTo(1);
		assertThat(s.approvedAmount()).isEqualByComparingTo("50.00");
		assertThat(s.failed().amount()).isEqualByComparingTo("1.00");
		assertThat(s.pending().amount()).isEqualByComparingTo("2.00");
		assertThat(s.totalCount()).isEqualTo(3);
		assertThat(s.approvalRate()).isEqualByComparingTo("0.5000");
		assertThat(s.averageApprovedTicket()).isEqualByComparingTo("50.00");
		// Only pending: no settled transaction -> null rate, no ticket.
		Summary delta = ranking.get(3).summary();
		assertThat(delta.approvalRate()).isNull();
		assertThat(delta.averageApprovedTicket()).isNull();
		assertThat(delta.approvedAmount()).isEqualTo(new BigDecimal("0.00"));
		// Each ranked summary equals the merchant summary of that tenant.
		assertThat(ranking.get(1).summary()).isEqualTo(merchantService().summary(r.alpha().tenant().getId(), feb()));
	}

	@Test
	void byTenantHonoursTheLimitAndValidatesIt() {
		seedRanking();
		assertThat(adminService().byTenant(feb(), 2)).hasSize(2);
		assertThat(adminService().byTenant(feb(), 100)).hasSize(4);
		assertThatThrownBy(() -> adminService().byTenant(feb(), 0)).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> adminService().byTenant(feb(), 101)).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> adminService().byTenant(feb(), -1)).isInstanceOf(InvalidQueryException.class);
	}

	@Test
	void byTenantApprovedAmountsAddUpToThePlatformApprovedAmount() {
		seedFebruary();
		seedRanking();
		BigDecimal sum = adminService().byTenant(feb(), 100).stream().map(t -> t.summary().approvedAmount())
				.reduce(new BigDecimal("0.00"), BigDecimal::add);
		assertThat(sum).isEqualByComparingTo(adminService().summary(null, feb()).approvedAmount());
	}

	// ---------------- overview ----------------

	@Test
	void overviewCountsTenantsByFlagAndSplitsMonthTodayAndStalePending() {
		PlatformOverview before = adminService().overview();
		Merchant a = namedMerchant("Active");
		Merchant off = namedMerchant("Off");
		off.tenant().deactivate();
		Merchant blocked = namedMerchant("Blocked");
		blocked.tenant().block();
		Merchant both = namedMerchant("Both");
		both.tenant().deactivate();
		both.tenant().block();
		tenants.saveAllAndFlush(List.of(off.tenant(), blocked.tenant(), both.tenant()));

		Instant dayStart = Instant.parse("2026-02-15T05:00:00Z");
		seedTransaction(a, "monthStart", "10.00", TransactionStatus.APPROVED, FEB_FROM);
		seedTransaction(a, "janLast", "5.00", TransactionStatus.APPROVED, FEB_FROM.minusSeconds(1));
		seedTransaction(a, "yesterdayLocal", "99.00", TransactionStatus.APPROVED, dayStart.minusSeconds(1));
		seedTransaction(a, "todayStart", "20.00", TransactionStatus.APPROVED, dayStart);
		seedTransaction(a, "today2", "7.00", TransactionStatus.APPROVED, Instant.parse("2026-02-15T10:00:00Z"));
		seedTransaction(a, "todayDeclined", "3.00", TransactionStatus.DECLINED, Instant.parse("2026-02-15T11:00:00Z"));
		seedTransaction(a, "pOld", "1.00", TransactionStatus.PENDING, Instant.parse("2026-02-15T11:49:59Z"));
		seedTransaction(a, "pEdge", "1.00", TransactionStatus.PENDING, Instant.parse("2026-02-15T11:50:00Z"));
		seedTransaction(a, "pNew", "1.00", TransactionStatus.PENDING, Instant.parse("2026-02-15T11:55:00Z"));
		seedTransaction(a, "pAncient", "1.00", TransactionStatus.PENDING, Instant.parse("2026-01-20T11:55:00Z"));
		seedTransaction(off, "failed", "4.00", TransactionStatus.FAILED, Instant.parse("2026-02-10T15:00:00Z"));

		PlatformOverview o = adminService().overview();
		assertThat(o.tenants().total() - before.tenants().total()).isEqualTo(4);
		assertThat(o.tenants().active() - before.tenants().active()).isEqualTo(2);
		assertThat(o.tenants().inactive() - before.tenants().inactive()).isEqualTo(2);
		assertThat(o.tenants().blocked() - before.tenants().blocked()).isEqualTo(2);

		assertThat(o.periodStart()).isEqualTo(FEB_FROM);
		assertThat(o.periodEnd()).isEqualTo(FEB_TO);
		// Month: 4 approved (10 + 99 + 20 + 7), 1 declined, 3 pending in February, 1 failed; January rows excluded.
		assertThat(o.totalCount()).isEqualTo(9);
		assertThat(o.approvedCount()).isEqualTo(4);
		assertThat(o.approvedAmount()).isEqualByComparingTo("136.00");
		assertThat(o.approvalRate()).isEqualByComparingTo("0.6667"); // 4 / (4 + 1 declined + 1 failed)
		// Today (Guayaquil day starting 05:00Z): 2 approved + 1 declined + 3 pending.
		assertThat(o.todayCount()).isEqualTo(6);
		assertThat(o.todayApprovedAmount()).isEqualByComparingTo("27.00");
		assertThat(o.todayApprovedAmount().scale()).isEqualTo(2);
		// PENDING strictly older than 10 minutes: pOld and pAncient (the edge one is exactly 10 minutes old).
		assertThat(o.pendingOlderThanMinutes()).isEqualTo(2);
		assertThat(o.pendingThresholdMinutes()).isEqualTo(RECONCILE_AFTER_MINUTES);
	}

	@Test
	void overviewWithoutTransactionsHasZerosAndANullApprovalRate() {
		PlatformOverview o = adminService().overview();
		assertThat(o.totalCount()).isZero();
		assertThat(o.approvalRate()).isNull();
		assertThat(o.approvedAmount()).isEqualTo(new BigDecimal("0.00"));
		assertThat(o.todayApprovedAmount()).isEqualTo(new BigDecimal("0.00"));
		assertThat(o.pendingOlderThanMinutes()).isZero();
	}

	// ---------------- limits alerts ----------------

	/** Count and amount at, around and over the 80% line, plus tenants that must never appear. */
	private void seedLimits() {
		Instant in = Instant.parse("2026-02-10T15:00:00Z");
		Merchant bravo = namedMerchant("Bravo"); // count 8/10 = 80.00 (PENDING counts); declined/failed do not
		setLimits(bravo, null, 10, "100000.00");
		seedMany(bravo, "x", 4, "1.00", TransactionStatus.PENDING, in);
		seedMany(bravo, "y", 4, "1.00", TransactionStatus.APPROVED, in);
		seedMany(bravo, "z", 5, "1.00", TransactionStatus.DECLINED, in);
		seedMany(bravo, "w", 5, "1.00", TransactionStatus.FAILED, in);
		Merchant alpha = namedMerchant("Alpha"); // amount 8000/10000 = 80.00, no count limit
		setLimits(alpha, null, null, "10000.00");
		seedTransaction(alpha, "a", "8000.00", TransactionStatus.APPROVED, in);
		Merchant charlie = namedMerchant("Charlie"); // 7999.50 -> 79.995 -> 80.00 (as the merchant report shows)
		setLimits(charlie, null, null, "10000.00");
		seedTransaction(charlie, "a", "7999.50", TransactionStatus.APPROVED, in);
		Merchant justBelow = namedMerchant("JustBelow"); // 79.99
		setLimits(justBelow, null, null, "10000.00");
		seedTransaction(justBelow, "a", "7999.00", TransactionStatus.APPROVED, in);
		Merchant omega = namedMerchant("Omega"); // 3/2 = 150.00
		setLimits(omega, null, 2, null);
		seedMany(omega, "o", 3, "1.00", TransactionStatus.APPROVED, in);
		Merchant mixed = namedMerchant("Mixed"); // count 10%, amount 90.00% -> max 90.00
		setLimits(mixed, null, 100, "100.00");
		seedMany(mixed, "m", 9, "10.00", TransactionStatus.APPROVED, in);
		Merchant onlyMax = namedMerchant("OnlyMax"); // no monthly limit
		setLimits(onlyMax, "50.00", null, null);
		seedTransaction(onlyMax, "a", "50.00", TransactionStatus.APPROVED, in);
		Merchant noLimits = namedMerchant("NoLimits");
		seedTransaction(noLimits, "a", "50.00", TransactionStatus.APPROVED, in);
		Merchant january = namedMerchant("JanuaryOnly"); // all usage outside the month
		setLimits(january, null, 1, "10.00");
		seedTransaction(january, "a", "10.00", TransactionStatus.APPROVED, FEB_FROM.minusSeconds(1));
	}

	@Test
	void limitsAlertsListTenantsAtOrAboveTheThresholdOrderedByHighestPercent() {
		seedLimits();
		LimitsAlerts alerts = adminService().limitsAlerts(80, 50);

		assertThat(alerts.periodStart()).isEqualTo(FEB_FROM);
		assertThat(alerts.periodEnd()).isEqualTo(FEB_TO);
		assertThat(alerts.threshold()).isEqualTo(80);
		assertThat(alerts.alerts()).extracting(TenantLimitsAlert::tenantName)
				.containsExactly("Omega", "Mixed", "Alpha", "Bravo", "Charlie");
		assertThat(alerts.totalAlerts()).isEqualTo(5);

		TenantLimitsAlert omega = alerts.alerts().get(0);
		assertThat(omega.monthlyCount().limit()).isEqualTo(2);
		assertThat(omega.monthlyCount().used()).isEqualTo(3);
		assertThat(omega.monthlyCount().remaining()).isZero();
		assertThat(omega.monthlyCount().percentUsed()).isEqualByComparingTo("150.00");
		assertThat(omega.monthlyAmount().limit()).isNull();
		assertThat(omega.monthlyAmount().percentUsed()).isNull();
		assertThat(omega.monthlyAmount().used()).isEqualByComparingTo("3.00");

		TenantLimitsAlert mixed = alerts.alerts().get(1);
		assertThat(mixed.monthlyCount().percentUsed()).isEqualByComparingTo("9.00");
		assertThat(mixed.monthlyAmount().percentUsed()).isEqualByComparingTo("90.00");
		assertThat(mixed.monthlyAmount().remaining()).isEqualByComparingTo("10.00");

		TenantLimitsAlert charlie = alerts.alerts().get(4);
		assertThat(charlie.monthlyAmount().percentUsed()).isEqualByComparingTo("80.00");
		assertThat(charlie.tenantPublicId()).isNotNull();
	}

	@Test
	void limitsAlertsThresholdBoundaryIsInclusiveAndSeparates7999From8000() {
		seedLimits();
		List<String> at79 = adminService().limitsAlerts(79, 50).alerts().stream().map(TenantLimitsAlert::tenantName)
				.toList();
		List<String> at80 = adminService().limitsAlerts(80, 50).alerts().stream().map(TenantLimitsAlert::tenantName)
				.toList();
		List<String> at81 = adminService().limitsAlerts(81, 50).alerts().stream().map(TenantLimitsAlert::tenantName)
				.toList();
		assertThat(at79).contains("JustBelow").hasSize(6);
		assertThat(at80).doesNotContain("JustBelow").contains("Alpha", "Bravo", "Charlie");
		assertThat(at81).containsExactly("Omega", "Mixed");
		assertThat(adminService().limitsAlerts(200, 50).alerts()).isEmpty();
		assertThat(adminService().limitsAlerts(151, 50).alerts()).isEmpty();
		assertThat(adminService().limitsAlerts(150, 50).alerts()).extracting(TenantLimitsAlert::tenantName)
				.containsExactly("Omega");
	}

	@Test
	void limitsAlertsExcludeTenantsWithoutMonthlyLimitsAndUsageOutsideTheMonth() {
		seedLimits();
		assertThat(adminService().limitsAlerts(1, 50).alerts()).extracting(TenantLimitsAlert::tenantName)
				.doesNotContain("OnlyMax", "NoLimits", "JanuaryOnly");
	}

	@Test
	void limitsAlertsUsageMatchesWhatTheLimitsEnforcerCounts() {
		seedLimits();
		LimitsEnforcer enforcer = enforcer();
		for (TenantLimitsAlert alert : adminService().limitsAlerts(1, 50).alerts()) {
			Tenant t = tenants.findByPublicId(alert.tenantPublicId()).orElseThrow();
			LimitsEnforcer.Usage usage = enforcer.usage(t.getId());
			assertThat(alert.monthlyCount().used()).as(alert.tenantName()).isEqualTo(usage.count());
			assertThat(alert.monthlyAmount().used()).as(alert.tenantName()).isEqualByComparingTo(usage.amount());
			// ... and the same blocks as the merchant limits-usage report.
			var merchant = merchantService().limitsUsage(t.getId());
			assertThat(alert.monthlyCount()).isEqualTo(merchant.monthlyCount());
			assertThat(alert.monthlyAmount()).isEqualTo(merchant.monthlyAmount());
		}
	}

	@Test
	void limitsAlertsAreLimitedAfterOrderingAndValidated() {
		seedLimits();
		LimitsAlerts two = adminService().limitsAlerts(80, 2);
		assertThat(two.alerts()).extracting(TenantLimitsAlert::tenantName).containsExactly("Omega", "Mixed");
		assertThat(two.totalAlerts()).isEqualTo(5);
		assertThatThrownBy(() -> adminService().limitsAlerts(0, 10)).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> adminService().limitsAlerts(201, 10)).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> adminService().limitsAlerts(80, 0)).isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> adminService().limitsAlerts(80, 201)).isInstanceOf(InvalidQueryException.class);
	}

	@Test
	void limitsAlertsBreakEqualPercentsByNameThenStableId() {
		Instant in = Instant.parse("2026-02-10T15:00:00Z");
		Merchant z = namedMerchant("Tie");
		Merchant y = namedMerchant("Tie");
		for (Merchant m : List.of(z, y)) {
			setLimits(m, null, 1, null);
			seedTransaction(m, "a", "1.00", TransactionStatus.APPROVED, in);
		}
		List<TenantLimitsAlert> tied = adminService().limitsAlerts(100, 50).alerts().stream()
				.filter(a -> a.tenantName().equals("Tie")).toList();
		assertThat(tied).hasSize(2);
		assertThat(adminService().limitsAlerts(100, 50).alerts().stream().filter(a -> a.tenantName().equals("Tie"))
				.toList()).isEqualTo(tied);
	}

	// ---------------- statements ----------------

	private record Counts(long summary, long summaryOfTenant, long timeseries, long byGateway, long byTenant,
			long overview, long limitsAlerts, long entityLoadsPlatform) {
	}

	private Counts measure(UUID tenant) {
		AdminReportsService admin = adminService();
		Statistics stats = statistics();
		em.flush();
		em.clear();
		stats.clear();
		admin.summary(null, feb());
		long summary = stats.getPrepareStatementCount();
		stats.clear();
		admin.summary(tenant, feb());
		long summaryOfTenant = stats.getPrepareStatementCount();
		stats.clear();
		admin.timeseries(null, feb(), Granularity.DAY);
		long timeseries = stats.getPrepareStatementCount();
		stats.clear();
		admin.byGateway(null, feb());
		long byGateway = stats.getPrepareStatementCount();
		stats.clear();
		admin.byTenant(feb(), 100);
		long byTenant = stats.getPrepareStatementCount();
		stats.clear();
		admin.overview();
		long overview = stats.getPrepareStatementCount();
		stats.clear();
		admin.limitsAlerts(10, 100);
		long alerts = stats.getPrepareStatementCount();
		long loads = stats.getEntityLoadCount();
		return new Counts(summary, summaryOfTenant, timeseries, byGateway, byTenant, overview, alerts, loads);
	}

	@Test
	void statementCountsAreConstantRegardlessOfTheNumberOfTenants() {
		Merchant first = namedMerchant("First");
		setLimits(first, null, 10, "100.00");
		seedTransaction(first, "a", "5.00", TransactionStatus.APPROVED, Instant.parse("2026-02-10T15:00:00Z"));
		Counts one = measure(pid(first));

		for (int i = 0; i < 15; i++) {
			Merchant m = namedMerchant("Many " + i);
			setLimits(m, null, 10, "100.00");
			seedTransaction(m, "a", "5.00", TransactionStatus.APPROVED, Instant.parse("2026-02-10T15:00:00Z"));
			seedTransaction(m, "b", "5.00", TransactionStatus.PENDING, Instant.parse("2026-02-12T15:00:00Z"));
		}
		Counts many = measure(pid(first));

		assertThat(many).isEqualTo(one);
		assertThat(many.summary()).isEqualTo(1);
		assertThat(many.summaryOfTenant()).isEqualTo(2); // tenant lookup by public id + the aggregate
		assertThat(many.timeseries()).isEqualTo(1);
		assertThat(many.byGateway()).isEqualTo(1);
		assertThat(many.byTenant()).isEqualTo(1);
		assertThat(many.limitsAlerts()).isEqualTo(1);
		assertThat(many.overview()).isEqualTo(4); // tenant flags, month, today, stale pending
	}
}
