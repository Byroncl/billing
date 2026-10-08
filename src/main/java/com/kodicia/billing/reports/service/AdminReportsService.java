package com.kodicia.billing.reports.service;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.reports.domain.Bucket;
import com.kodicia.billing.reports.domain.GatewaySummary;
import com.kodicia.billing.reports.domain.LimitsAlerts;
import com.kodicia.billing.reports.domain.PlatformOverview;
import com.kodicia.billing.reports.domain.PlatformOverview.TenantCounts;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.domain.TenantLimitsAlert;
import com.kodicia.billing.reports.domain.TenantSummary;
import com.kodicia.billing.shared.InvalidQueryException;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.tenants.repository.TenantRepository.FlagCounts;
import com.kodicia.billing.transactions.domain.MonthWindow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.LimitUsageRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cross-tenant reports for Kodicia staff. The same numbers as {@link ReportsService} (it is reused for the
 * single-tenant case and for the shaping of every aggregate), computed over all tenants by dedicated GROUP BY
 * statements. Every report costs a constant number of statements whatever the number of tenants: nothing is
 * computed per tenant. No web types and no internal ids leave this class (tenants are identified by public id).
 */
@Service
@Transactional(readOnly = true)
public class AdminReportsService {

	public static final int MAX_TENANT_LIMIT = 100;
	public static final int DEFAULT_TENANT_LIMIT = 10;
	public static final int MAX_ALERT_LIMIT = 200;
	public static final int DEFAULT_ALERT_LIMIT = 50;
	public static final int MAX_THRESHOLD = 200;
	public static final int DEFAULT_THRESHOLD = 80;

	private static final BigDecimal ZERO_MONEY = new BigDecimal("0.00");

	private final ReportsService reports;
	private final TransactionReportRepository repository;
	private final TenantRepository tenants;
	private final int pendingThresholdMinutes;
	private final Clock clock;

	public AdminReportsService(ReportsService reports, TransactionReportRepository repository,
			TenantRepository tenants,
			@Value("${kodicia.outbox.reconcile-after-minutes:10}") int pendingThresholdMinutes, Clock clock) {
		this.reports = reports;
		this.repository = repository;
		this.tenants = tenants;
		this.pendingThresholdMinutes = pendingThresholdMinutes;
		this.clock = clock;
	}

	/** Same defaults and rules as the merchant reports. */
	public ReportRange range(Instant from, Instant to) {
		return reports.range(from, to);
	}

	/**
	 * Platform-wide when {@code tenantPublicId} is null, otherwise that tenant's figures (identical to its merchant
	 * report).
	 *
	 * @throws TenantNotFoundException for an unknown {@code tenantPublicId}
	 */
	public Summary summary(UUID tenantPublicId, ReportRange range) {
		if (tenantPublicId != null) {
			return reports.summary(tenantId(tenantPublicId), range);
		}
		return ReportsService.summarize(repository.totalsByStatusAllTenants(range.from(), range.to()));
	}

	public List<Bucket> timeseries(UUID tenantPublicId, ReportRange range, Granularity granularity) {
		if (tenantPublicId != null) {
			return reports.timeseries(tenantId(tenantPublicId), range, granularity);
		}
		return ReportsService.buildTimeseries(range, granularity,
				offset -> repository.dailyTotalsAllTenants(range.from(), range.to(), offset));
	}

	public List<GatewaySummary> byGateway(UUID tenantPublicId, ReportRange range) {
		if (tenantPublicId != null) {
			return reports.byGateway(tenantId(tenantPublicId), range);
		}
		return ReportsService.groupByGateway(repository.totalsByGatewayAndStatusAllTenants(range.from(), range.to()));
	}

	/**
	 * The top {@code limit} (1..100) tenants of the period by approved amount, then name; only tenants with
	 * transactions in the period.
	 *
	 * @throws InvalidQueryException when {@code limit} is outside 1..100
	 */
	public List<TenantSummary> byTenant(ReportRange range, int limit) {
		if (limit < 1 || limit > MAX_TENANT_LIMIT) {
			throw new InvalidQueryException("limit must be between 1 and " + MAX_TENANT_LIMIT);
		}
		return repository.rankTenants(range.from(), range.to(), limit).stream()
				.map(r -> new TenantSummary(r.publicId(), r.name(), r.slug(), ReportsService.summarize(
						List.of(r.pending(), r.approved(), r.declined(), r.failed(), r.canceled(), r.expired()))))
				.toList();
	}

	/** Current Guayaquil month and day totals, tenant flags and stuck in-flight payments: four statements. */
	public PlatformOverview overview() {
		Instant now = clock.instant();
		MonthWindow month = MonthWindow.containing(now, BillingConstants.ZONE);
		LocalDate today = now.atZone(BillingConstants.ZONE).toLocalDate();
		Instant dayStart = today.atStartOfDay(BillingConstants.ZONE).toInstant();
		Instant dayEnd = today.plusDays(1).atStartOfDay(BillingConstants.ZONE).toInstant();

		FlagCounts flags = tenants.countFlags();
		Summary monthly = ReportsService.summarize(repository.totalsByStatusAllTenants(month.from(), month.to()));
		Summary daily = ReportsService.summarize(repository.totalsByStatusAllTenants(dayStart, dayEnd));
		long stuck = repository.countPendingCreatedBefore(now.minus(Duration.ofMinutes(pendingThresholdMinutes)));
		return new PlatformOverview(new TenantCounts(flags.total(), flags.active(), flags.inactive(), flags.blocked()),
				month.from(), month.to(), monthly.totalCount(), monthly.approved().count(), monthly.approvedAmount(),
				monthly.approvalRate(), daily.totalCount(), daily.approvedAmount(), stuck, pendingThresholdMinutes);
	}

	/**
	 * Tenants whose current-month usage of the monthly count or amount limit is at least {@code threshold} percent
	 * (rounded to 2 decimals like the merchant report), highest percentage first, then name; at most {@code limit}
	 * of them, with the total number of alerting tenants. In-flight + APPROVED count, as in the limits enforcer.
	 *
	 * @throws InvalidQueryException when {@code threshold} is outside 1..200 or {@code limit} outside 1..200
	 */
	public LimitsAlerts limitsAlerts(int threshold, int limit) {
		if (threshold < 1 || threshold > MAX_THRESHOLD) {
			throw new InvalidQueryException("threshold must be between 1 and " + MAX_THRESHOLD);
		}
		if (limit < 1 || limit > MAX_ALERT_LIMIT) {
			throw new InvalidQueryException("limit must be between 1 and " + MAX_ALERT_LIMIT);
		}
		MonthWindow month = MonthWindow.containing(clock.instant(), BillingConstants.ZONE);
		List<TenantLimitsAlert> all = repository.limitUsageAtOrAbove(month.from(), month.to(), threshold).stream()
				.map(AdminReportsService::alert)
				.sorted(Comparator.comparing(AdminReportsService::highestPercent).reversed()
						.thenComparing(TenantLimitsAlert::tenantName)
						.thenComparing(a -> a.tenantPublicId().toString()))
				.toList();
		return new LimitsAlerts(month.from(), month.to(), threshold, all.size(),
				all.size() <= limit ? all : all.subList(0, limit));
	}

	private static TenantLimitsAlert alert(LimitUsageRow r) {
		return new TenantLimitsAlert(r.tenantPublicId(), r.tenantName(),
				ReportsService.countUsage(r.countLimit(), r.usedCount()),
				ReportsService.amountUsage(r.amountLimit(), r.usedAmount() == null ? ZERO_MONEY : r.usedAmount(),
						r.refundedAmount() == null ? ZERO_MONEY : r.refundedAmount()));
	}

	private static BigDecimal highestPercent(TenantLimitsAlert a) {
		BigDecimal count = a.monthlyCount().percentUsed();
		BigDecimal amount = a.monthlyAmount().percentUsed();
		if (count == null) {
			return amount;
		}
		return amount == null ? count : count.max(amount);
	}

	private Long tenantId(UUID publicId) {
		return tenants.findByPublicId(publicId).orElseThrow(() -> new TenantNotFoundException(publicId)).getId();
	}
}
