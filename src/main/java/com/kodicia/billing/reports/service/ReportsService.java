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
import java.util.function.LongFunction;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant-scoped report computation with no web types, so a later admin variant can reuse it. {@link AdminReportsService} reuses its shaping helpers. All sums and counts are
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
		return groupByGateway(reports.totalsByGatewayAndStatus(tenantId, range.from(), range.to()));
	}

	/** Shared with the admin variant: folds the (gateway, status) rows into one summary per gateway code. */
	static List<GatewaySummary> groupByGateway(List<GatewayStatusRow> rows) {
		Map<String, List<StatusRow>> byCode = new TreeMap<>();
		for (GatewayStatusRow row : rows) {
			byCode.computeIfAbsent(row.gatewayCode(), k -> new ArrayList<>())
					.add(new StatusRow(row.status(), row.count(), row.amount(), row.refunded()));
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
		return buildTimeseries(range, granularity,
				offset -> reports.dailyTotals(tenantId, range.from(), range.to(), offset));
	}

	/** Shared with the admin variant: {@code dailyRows} runs the one aggregate query for the given UTC offset. */
	static List<Bucket> buildTimeseries(ReportRange range, Granularity granularity,
			LongFunction<List<DayRow>> dailyRows) {
		LocalDate first = range.from().atZone(BillingConstants.ZONE).toLocalDate();
		LocalDate last = range.to().minusNanos(1).atZone(BillingConstants.ZONE).toLocalDate();
		List<LocalDate> starts = bucketStarts(first, last, granularity);
		long offset = DayOffset.seconds(BillingConstants.ZONE, range.from(), range.to());
		Map<LocalDate, long[]> counts = new TreeMap<>();
		Map<LocalDate, BigDecimal> amounts = new TreeMap<>();
		for (DayRow row : dailyRows.apply(offset)) {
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
		CountUsage count = countUsage(l == null ? null : l.getMonthlyTransactionCountLimit(), used.count());
		AmountUsage amount = amountUsage(l == null ? null : l.getMonthlyTransactionAmountLimit(), used.amount(), used.refunded());
		return new LimitsUsage(window.from(), window.to(), l == null ? null : l.getMaxTransactionAmount(), count,
				amount);
	}

	/** The count block of the limits report (shared with the admin alerts so both show the same numbers). */
	static CountUsage countUsage(Integer limit, long used) {
		return new CountUsage(limit, used, limit == null ? null : Math.max(0L, limit - used),
				limit == null ? null : percent(BigDecimal.valueOf(used), BigDecimal.valueOf(limit)));
	}

	/** The amount block of the limits report (shared with the admin alerts). */
	static AmountUsage amountUsage(BigDecimal limit, BigDecimal used, BigDecimal refunded) {
		BigDecimal usedAmount = used.setScale(2, RoundingMode.HALF_UP);
		return new AmountUsage(limit, usedAmount,
				limit == null ? null : limit.subtract(usedAmount).max(ZERO_MONEY).setScale(2, RoundingMode.HALF_UP),
				limit == null ? null : percent(usedAmount, limit), refunded.setScale(2, RoundingMode.HALF_UP));
	}

	private static BigDecimal percent(BigDecimal used, BigDecimal limit) {
		return used.multiply(BigDecimal.valueOf(100)).divide(limit, 2, RoundingMode.HALF_UP);
	}

	static Summary summarize(List<StatusRow> rows) {
		Map<TransactionStatus, StatusTotal> byStatus = new EnumMap<>(TransactionStatus.class);
		rows.forEach(r -> byStatus.merge(r.status(), new StatusTotal(r.count(), r.amount()),
				(a, b) -> new StatusTotal(a.count() + b.count(), a.amount().add(b.amount()))));
		Function<TransactionStatus, StatusTotal> get = s -> byStatus.getOrDefault(s, StatusTotal.ZERO);
		// "pending" is every in-flight status (PENDING, QUEUED, AWAITING_PAYMENT).
		StatusTotal pending = TransactionStatus.IN_FLIGHT.stream().map(get).reduce(StatusTotal.ZERO,
				(a, b) -> new StatusTotal(a.count() + b.count(), a.amount().add(b.amount())));
		StatusTotal approved = get.apply(TransactionStatus.APPROVED);
		StatusTotal declined = get.apply(TransactionStatus.DECLINED);
		StatusTotal failed = get.apply(TransactionStatus.FAILED);
		StatusTotal canceled = get.apply(TransactionStatus.CANCELED);
		StatusTotal expired = get.apply(TransactionStatus.EXPIRED);
		long total = byStatus.values().stream().mapToLong(StatusTotal::count).sum();
		// Canceled and expired payments are customer behavior and are reported separately: they stay out of the rate.
		long settled = approved.count() + declined.count() + failed.count();
		BigDecimal rate = settled == 0 ? null
				: BigDecimal.valueOf(approved.count()).divide(BigDecimal.valueOf(settled), 4, RoundingMode.HALF_UP);
		BigDecimal average = approved.count() == 0 ? null
				: approved.amount().divide(BigDecimal.valueOf(approved.count()), 2, RoundingMode.HALF_UP);
		BigDecimal refunded = rows.stream().map(StatusRow::refunded).reduce(ZERO_MONEY, BigDecimal::add);
		return new Summary(pending, approved, declined, failed, canceled, expired, total, approved.amount(), rate, average,
				refunded);
	}
}
