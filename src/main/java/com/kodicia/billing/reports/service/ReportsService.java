package com.kodicia.billing.reports.service;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.repository.TenantLimitsRepository;
import com.kodicia.billing.reports.domain.Bucket;
import com.kodicia.billing.reports.domain.GatewaySummary;
import com.kodicia.billing.reports.domain.LimitsUsage;
import com.kodicia.billing.reports.domain.LimitsUsage.AmountUsage;
import com.kodicia.billing.reports.domain.LimitsUsage.CountUsage;
import com.kodicia.billing.reports.domain.StatusTotal;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.shared.InvalidQueryException;
import com.kodicia.billing.transactions.domain.MonthWindow;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionReportRepository;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.DayRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.GatewayStatusRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.StatusRow;
import com.kodicia.billing.transactions.service.LimitsEnforcer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant-scoped report computation with no web types, so a later admin variant can reuse it. All sums and counts are
 * produced by GROUP BY queries; this class only shapes the (few) aggregate rows: zero-filling buckets, ratios and
 * the roll-up of days into months. Days and months are Guayaquil calendar days and months.
 */
@Service
@Transactional(readOnly = true)
public class ReportsService {

	/** Hard cap on timeseries buckets (a full 366-day range at day granularity, plus nothing). */
	static final int MAX_BUCKETS = 366;

	private static final BigDecimal ZERO_MONEY = new BigDecimal("0.00");

	private final TransactionReportRepository reports;
	private final TenantLimitsRepository limits;
	private final LimitsEnforcer limitsEnforcer;
	private final Clock clock;

	public ReportsService(TransactionReportRepository reports, TenantLimitsRepository limits,
			LimitsEnforcer limitsEnforcer, Clock clock) {
		this.reports = reports;
		this.limits = limits;
		this.limitsEnforcer = limitsEnforcer;
		this.clock = clock;
	}

	/** Resolves the optional request bounds (defaults and validation) against this service's clock. */
	public ReportRange range(Instant from, Instant to) {
		return ReportRange.resolve(from, to, clock);
	}

	public Summary summary(Long tenantId, ReportRange range) {
		return summarize(reports.totalsByStatus(tenantId, range.from(), range.to()));
	}

	/** One summary per gateway code that has transactions in the range, ordered by code. */
	public List<GatewaySummary> byGateway(Long tenantId, ReportRange range) {
		Map<String, List<StatusRow>> byCode = new TreeMap<>();
		for (GatewayStatusRow row : reports.totalsByGatewayAndStatus(tenantId, range.from(), range.to())) {
			byCode.computeIfAbsent(row.gatewayCode(), k -> new ArrayList<>())
					.add(new StatusRow(row.status(), row.count(), row.amount()));
		}
		return byCode.entrySet().stream().map(e -> new GatewaySummary(e.getKey(), summarize(e.getValue()))).toList();
	}

	/**
	 * Buckets in Guayaquil, empty ones included with zeros. The first and last bucket may be partial: only
	 * transactions inside {@code [from, to)} are counted.
	 *
	 * @throws InvalidQueryException when the range touches more than 366 buckets
	 */
	public List<Bucket> timeseries(Long tenantId, ReportRange range, Granularity granularity) {
		LocalDate first = range.from().atZone(BillingConstants.ZONE).toLocalDate();
		LocalDate last = range.to().minusNanos(1).atZone(BillingConstants.ZONE).toLocalDate();
		List<LocalDate> starts = bucketStarts(first, last, granularity);
		long offset = DayOffset.seconds(BillingConstants.ZONE, range.from(), range.to());
		Map<LocalDate, long[]> counts = new TreeMap<>();
		Map<LocalDate, BigDecimal> amounts = new TreeMap<>();
		for (DayRow row : reports.dailyTotals(tenantId, range.from(), range.to(), offset)) {
			LocalDate day = LocalDate.ofEpochDay(row.localEpochDay());
			LocalDate key = granularity == Granularity.MONTH ? day.withDayOfMonth(1) : day;
			long[] c = counts.computeIfAbsent(key, k -> new long[2]);
			c[0] += row.count();
			c[1] += row.approvedCount();
			amounts.merge(key, row.approvedAmount(), BigDecimal::add);
		}
		return starts.stream().map(start -> {
			long[] c = counts.getOrDefault(start, new long[2]);
			return new Bucket(start, c[0], c[1], amounts.getOrDefault(start, ZERO_MONEY));
		}).toList();
	}

	private static List<LocalDate> bucketStarts(LocalDate first, LocalDate last, Granularity granularity) {
		List<LocalDate> starts = new ArrayList<>();
		LocalDate cursor = granularity == Granularity.MONTH ? first.withDayOfMonth(1) : first;
		while (!cursor.isAfter(last)) {
			if (starts.size() == MAX_BUCKETS) {
				throw new InvalidQueryException("The range spans more than " + MAX_BUCKETS + " buckets");
			}
			starts.add(cursor);
			cursor = granularity == Granularity.MONTH ? cursor.plusMonths(1) : cursor.plusDays(1);
		}
		return starts;
	}

	/** Usage of the tenant's limits in the current Guayaquil month, counted exactly like {@link LimitsEnforcer}. */
	public LimitsUsage limitsUsage(Long tenantId) {
		MonthWindow window = limitsEnforcer.currentWindow();
		TenantLimits l = limits.findByTenantId(tenantId).orElse(null);
		LimitsEnforcer.Usage used = limitsEnforcer.usage(tenantId);
		Integer countLimit = l == null ? null : l.getMonthlyTransactionCountLimit();
		BigDecimal amountLimit = l == null ? null : l.getMonthlyTransactionAmountLimit();
		CountUsage count = new CountUsage(countLimit, used.count(),
				countLimit == null ? null : Math.max(0L, countLimit - used.count()),
				countLimit == null ? null : percent(BigDecimal.valueOf(used.count()), BigDecimal.valueOf(countLimit)));
		BigDecimal usedAmount = used.amount().setScale(2, RoundingMode.HALF_UP);
		AmountUsage amount = new AmountUsage(amountLimit, usedAmount,
				amountLimit == null ? null : amountLimit.subtract(usedAmount).max(ZERO_MONEY).setScale(2, RoundingMode.HALF_UP),
				amountLimit == null ? null : percent(usedAmount, amountLimit));
		return new LimitsUsage(window.from(), window.to(), l == null ? null : l.getMaxTransactionAmount(), count,
				amount);
	}

	private static BigDecimal percent(BigDecimal used, BigDecimal limit) {
		return used.multiply(BigDecimal.valueOf(100)).divide(limit, 2, RoundingMode.HALF_UP);
	}

	private static Summary summarize(List<StatusRow> rows) {
		Map<TransactionStatus, StatusTotal> byStatus = new EnumMap<>(TransactionStatus.class);
		rows.forEach(r -> byStatus.merge(r.status(), new StatusTotal(r.count(), r.amount()),
				(a, b) -> new StatusTotal(a.count() + b.count(), a.amount().add(b.amount()))));
		Function<TransactionStatus, StatusTotal> get = s -> byStatus.getOrDefault(s, StatusTotal.ZERO);
		StatusTotal pending = get.apply(TransactionStatus.PENDING);
		StatusTotal approved = get.apply(TransactionStatus.APPROVED);
		StatusTotal declined = get.apply(TransactionStatus.DECLINED);
		StatusTotal failed = get.apply(TransactionStatus.FAILED);
		long total = byStatus.values().stream().mapToLong(StatusTotal::count).sum();
		long settled = approved.count() + declined.count() + failed.count();
		BigDecimal rate = settled == 0 ? null
				: BigDecimal.valueOf(approved.count()).divide(BigDecimal.valueOf(settled), 4, RoundingMode.HALF_UP);
		BigDecimal average = approved.count() == 0 ? null
				: approved.amount().divide(BigDecimal.valueOf(approved.count()), 2, RoundingMode.HALF_UP);
		return new Summary(pending, approved, declined, failed, total, approved.amount(), rate, average);
	}
}
