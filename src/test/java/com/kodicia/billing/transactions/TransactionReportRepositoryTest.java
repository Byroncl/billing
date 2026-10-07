package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionReportRepository;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.DayRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.GatewayStatusRow;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.StatusRow;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The aggregate queries run in the database (GROUP BY) and are scoped to one tenant and a half-open range. */
public class TransactionReportRepositoryTest extends ReportsTestSupport {

	static final long GUAYAQUIL_OFFSET_SECONDS = -5 * 3600;

	@Autowired
	TransactionReportRepository reports;

	private static long epochDay(String isoDate) {
		return LocalDate.parse(isoDate).toEpochDay();
	}

	@Test
	void totalsByStatusAreExactAndHalfOpen() {
		Fixture f = seedFebruary();
		List<StatusRow> rows = reports.totalsByStatus(f.m().tenant().getId(), FEB_FROM, FEB_TO);

		assertThat(rows).extracting(StatusRow::status).containsExactlyInAnyOrder(TransactionStatus.APPROVED,
				TransactionStatus.DECLINED, TransactionStatus.PENDING, TransactionStatus.FAILED);
		StatusRow approved = rows.stream().filter(r -> r.status() == TransactionStatus.APPROVED).findFirst()
				.orElseThrow();
		assertThat(approved.count()).isEqualTo(3);
		assertThat(approved.amount()).isEqualByComparingTo("35.50");
		assertThat(approved.amount().scale()).isEqualTo(2);
		assertThat(rows).filteredOn(r -> r.status() == TransactionStatus.DECLINED).singleElement()
				.satisfies(r -> assertThat(r.amount()).isEqualByComparingTo("7.00"));
	}

	@Test
	void totalsByStatusNeverCountOtherTenants() {
		Fixture f = seedFebruary();
		List<StatusRow> rows = reports.totalsByStatus(f.other().tenant().getId(), FEB_FROM, FEB_TO);
		assertThat(rows).singleElement().satisfies(r -> {
			assertThat(r.status()).isEqualTo(TransactionStatus.APPROVED);
			assertThat(r.count()).isEqualTo(1);
			assertThat(r.amount()).isEqualByComparingTo("1000.00");
		});
	}

	@Test
	void emptyRangeYieldsNoRows() {
		Fixture f = seedFebruary();
		assertThat(reports.totalsByStatus(f.m().tenant().getId(), Instant.parse("2025-01-01T05:00:00Z"),
				Instant.parse("2025-02-01T05:00:00Z"))).isEmpty();
		assertThat(reports.dailyTotals(f.m().tenant().getId(), Instant.parse("2025-01-01T05:00:00Z"),
				Instant.parse("2025-02-01T05:00:00Z"), GUAYAQUIL_OFFSET_SECONDS)).isEmpty();
	}

	@Test
	void totalsByGatewayJoinOnlyTheTenantsOwnGateways() {
		Fixture f = seedFebruary();
		List<GatewayStatusRow> rows = reports.totalsByGatewayAndStatus(f.m().tenant().getId(), FEB_FROM, FEB_TO);

		assertThat(rows).extracting(GatewayStatusRow::gatewayCode).containsOnly(f.code1(), f.code2());
		assertThat(rows).filteredOn(r -> r.gatewayCode().equals(f.code1()) && r.status() == TransactionStatus.APPROVED)
				.singleElement().satisfies(r -> {
					assertThat(r.count()).isEqualTo(2);
					assertThat(r.amount()).isEqualByComparingTo("15.50");
				});
		assertThat(rows).filteredOn(r -> r.gatewayCode().equals(f.code2()) && r.status() == TransactionStatus.FAILED)
				.singleElement().satisfies(r -> assertThat(r.amount()).isEqualByComparingTo("2.00"));
		assertThat(rows).noneMatch(r -> r.gatewayCode().equals(f.other().code()));
	}

	@Test
	void dailyTotalsBucketInGuayaquilNotUtc() {
		Fixture f = seedFebruary();
		List<DayRow> rows = reports.dailyTotals(f.m().tenant().getId(), FEB_FROM, FEB_TO, GUAYAQUIL_OFFSET_SECONDS);

		assertThat(rows).extracting(DayRow::localEpochDay).containsExactly(epochDay("2026-02-10"),
				epochDay("2026-02-11"), epochDay("2026-02-20"), epochDay("2026-02-28"));
		// Feb 10 local holds a1, a2 and d1 (d1 is 02:00Z of the 11th = 21:00 local of the 10th).
		DayRow feb10 = rows.get(0);
		assertThat(feb10.count()).isEqualTo(3);
		assertThat(feb10.approvedCount()).isEqualTo(2);
		assertThat(feb10.approvedAmount()).isEqualByComparingTo("15.50");
		// 2026-03-01T03:30Z is still Feb 28 locally.
		DayRow feb28 = rows.get(3);
		assertThat(feb28.count()).isEqualTo(1);
		assertThat(feb28.approvedAmount()).isEqualByComparingTo("20.00");
		// A day without approved rows still reports a zero approved amount.
		DayRow feb11 = rows.get(1);
		assertThat(feb11.approvedCount()).isZero();
		assertThat(feb11.approvedAmount()).isEqualByComparingTo("0");
	}

	@Test
	void dailyTotalsAreTenantScoped() {
		Fixture f = seedFebruary();
		assertThat(reports.dailyTotals(f.other().tenant().getId(), FEB_FROM, FEB_TO, GUAYAQUIL_OFFSET_SECONDS))
				.singleElement().satisfies(r -> {
					assertThat(r.localEpochDay()).isEqualTo(epochDay("2026-02-10"));
					assertThat(r.approvedAmount()).isEqualByComparingTo("1000.00");
				});
		Merchant stranger = merchant(ApiKeyScope.TRANSACTIONS_READ);
		assertThat(reports.dailyTotals(stranger.tenant().getId(), FEB_FROM, FEB_TO, GUAYAQUIL_OFFSET_SECONDS))
				.isEmpty();
	}
}
