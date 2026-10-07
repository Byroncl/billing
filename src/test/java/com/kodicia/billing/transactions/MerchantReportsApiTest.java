package com.kodicia.billing.transactions;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

public class MerchantReportsApiTest extends ReportsTestSupport {

	static final String REPORTS = "/api/v1/merchant/reports";
	static final String FEB = "?from=" + FEB_FROM + "&to=" + FEB_TO;

	private ResultActions call(Merchant m, String path) throws Exception {
		return mvc.perform(get(REPORTS + path).header(KEY_HEADER, m.apiKey()));
	}

	@Test
	void summaryReturnsPerStatusFiguresAndRatios() throws Exception {
		Fixture f = seedFebruary();
		call(f.m(), "/summary" + FEB).andExpect(status().isOk())
				.andExpect(jsonPath("$.from").value(FEB_FROM.toString()))
				.andExpect(jsonPath("$.to").value(FEB_TO.toString()))
				.andExpect(jsonPath("$.approved.count").value(3)).andExpect(jsonPath("$.approved.amount").value(35.5))
				.andExpect(jsonPath("$.declined.count").value(1)).andExpect(jsonPath("$.declined.amount").value(7.0))
				.andExpect(jsonPath("$.pending.count").value(1)).andExpect(jsonPath("$.pending.amount").value(3.0))
				.andExpect(jsonPath("$.failed.count").value(1)).andExpect(jsonPath("$.failed.amount").value(2.0))
				.andExpect(jsonPath("$.totalCount").value(6)).andExpect(jsonPath("$.approvedAmount").value(35.5))
				.andExpect(jsonPath("$.approvalRate").value(0.6))
				.andExpect(jsonPath("$.averageApprovedTicket").value(11.83))
				.andExpect(jsonPath("$.id").doesNotExist()).andExpect(jsonPath("$.tenantId").doesNotExist());
	}

	@Test
	void summaryNeverIncludesAnotherTenant() throws Exception {
		Fixture f = seedFebruary();
		call(f.other(), "/summary" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(1))
				.andExpect(jsonPath("$.approvedAmount").value(1000.0));
		Merchant stranger = merchant(ApiKeyScope.TRANSACTIONS_READ);
		call(stranger, "/summary" + FEB).andExpect(jsonPath("$.totalCount").value(0))
				.andExpect(jsonPath("$.approvedAmount").value(0.0));
	}

	@Test
	void emptySummaryHasZerosAndExplicitNullRatios() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		call(m, "/summary" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(0))
				.andExpect(jsonPath("$.approved.count").value(0)).andExpect(jsonPath("$.approved.amount").value(0.0))
				.andExpect(jsonPath("$.approvalRate").value(nullValue()))
				.andExpect(jsonPath("$.averageApprovedTicket").value(nullValue()));
	}

	@Test
	void summaryDefaultsToTheCurrentMonthInGuayaquil() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		seedTransaction(m, "now", "12.00", TransactionStatus.APPROVED, Instant.now());
		seedTransaction(m, "old", "50.00", TransactionStatus.APPROVED, Instant.now().minus(Duration.ofDays(40)));
		call(m, "/summary").andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(1))
				.andExpect(jsonPath("$.approvedAmount").value(12.0));
	}

	@Test
	void timeseriesReturnsZeroFilledDailyBuckets() throws Exception {
		Fixture f = seedFebruary();
		call(f.m(), "/timeseries" + FEB + "&granularity=day").andExpect(status().isOk())
				.andExpect(jsonPath("$.granularity").value("day")).andExpect(jsonPath("$.buckets", hasSize(28)))
				.andExpect(jsonPath("$.buckets[0].bucketStart").value("2026-02-01"))
				.andExpect(jsonPath("$.buckets[0].count").value(0))
				.andExpect(jsonPath("$.buckets[0].approvedAmount").value(0.0))
				.andExpect(jsonPath("$.buckets[9].bucketStart").value("2026-02-10"))
				.andExpect(jsonPath("$.buckets[9].count").value(3))
				.andExpect(jsonPath("$.buckets[9].approvedCount").value(2))
				.andExpect(jsonPath("$.buckets[9].approvedAmount").value(15.5))
				.andExpect(jsonPath("$.buckets[27].bucketStart").value("2026-02-28"))
				.andExpect(jsonPath("$.buckets[27].approvedAmount").value(20.0));
	}

	@Test
	void timeseriesDefaultsToDayGranularity() throws Exception {
		Fixture f = seedFebruary();
		call(f.m(), "/timeseries" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.granularity").value("day"))
				.andExpect(jsonPath("$.buckets", hasSize(28)));
	}

	@Test
	void timeseriesByMonthUsesGuayaquilMonths() throws Exception {
		Fixture f = seedFebruary();
		call(f.m(), "/timeseries?granularity=month&from=2026-01-15T05:00:00Z&to=2026-03-15T05:00:00Z")
				.andExpect(status().isOk()).andExpect(jsonPath("$.granularity").value("month"))
				.andExpect(jsonPath("$.buckets", hasSize(3)))
				.andExpect(jsonPath("$.buckets[0].bucketStart").value("2026-01-01"))
				.andExpect(jsonPath("$.buckets[0].approvedAmount").value(98.0))
				.andExpect(jsonPath("$.buckets[1].bucketStart").value("2026-02-01"))
				.andExpect(jsonPath("$.buckets[1].count").value(6))
				.andExpect(jsonPath("$.buckets[1].approvedAmount").value(35.5))
				.andExpect(jsonPath("$.buckets[2].approvedAmount").value(99.0));
	}

	@Test
	void timeseriesNeverIncludesAnotherTenant() throws Exception {
		Fixture f = seedFebruary();
		call(f.other(), "/timeseries" + FEB).andExpect(jsonPath("$.buckets[9].count").value(1))
				.andExpect(jsonPath("$.buckets[9].approvedAmount").value(1000.0))
				.andExpect(jsonPath("$.buckets[27].count").value(0));
	}

	@Test
	void byGatewayGroupsTheSummaryByGatewayCode() throws Exception {
		Fixture f = seedFebruary();
		// Gateways come ordered by code.
		int i1 = f.code1().compareTo(f.code2()) < 0 ? 0 : 1;
		int i2 = 1 - i1;
		call(f.m(), "/by-gateway" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.gateways", hasSize(2)))
				.andExpect(jsonPath("$.gateways[" + i1 + "].gatewayCode").value(f.code1()))
				.andExpect(jsonPath("$.gateways[" + i1 + "].totalCount").value(4))
				.andExpect(jsonPath("$.gateways[" + i1 + "].approved.amount").value(15.5))
				.andExpect(jsonPath("$.gateways[" + i2 + "].gatewayCode").value(f.code2()))
				.andExpect(jsonPath("$.gateways[" + i2 + "].failed.count").value(1))
				.andExpect(jsonPath("$.gateways[" + i2 + "].approvalRate").value(0.5))
				.andExpect(jsonPath("$.gateways[0].id").doesNotExist());
	}

	@Test
	void byGatewayNeverIncludesAnotherTenant() throws Exception {
		Fixture f = seedFebruary();
		call(f.other(), "/by-gateway" + FEB).andExpect(jsonPath("$.gateways", hasSize(1)))
				.andExpect(jsonPath("$.gateways[0].gatewayCode").value(f.other().code()))
				.andExpect(jsonPath("$.gateways[0].totalCount").value(1));
	}

	@Test
	void limitsUsageReportsTheCurrentMonth() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		setLimits(m, "50.00", 10, "200.00");
		seedTransaction(m, "a", "10.00", TransactionStatus.APPROVED, Instant.now());
		seedTransaction(m, "b", "5.00", TransactionStatus.PENDING, Instant.now());
		seedTransaction(m, "c", "7.00", TransactionStatus.DECLINED, Instant.now());
		seedTransaction(m, "old", "99.00", TransactionStatus.APPROVED, Instant.now().minus(Duration.ofDays(40)));
		call(m, "/limits-usage").andExpect(status().isOk()).andExpect(jsonPath("$.maxTransactionAmount").value(50.0))
				.andExpect(jsonPath("$.monthlyCount.limit").value(10)).andExpect(jsonPath("$.monthlyCount.used").value(2))
				.andExpect(jsonPath("$.monthlyCount.remaining").value(8))
				.andExpect(jsonPath("$.monthlyCount.percentUsed").value(20.0))
				.andExpect(jsonPath("$.monthlyAmount.limit").value(200.0))
				.andExpect(jsonPath("$.monthlyAmount.used").value(15.0))
				.andExpect(jsonPath("$.monthlyAmount.remaining").value(185.0))
				.andExpect(jsonPath("$.monthlyAmount.percentUsed").value(7.5))
				.andExpect(jsonPath("$.periodStart").exists()).andExpect(jsonPath("$.periodEnd").exists());
	}

	@Test
	void limitsUsageWithoutLimitsHasNullLimitsAndRealUsage() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		seedTransaction(m, "a", "10.00", TransactionStatus.APPROVED, Instant.now());
		call(m, "/limits-usage").andExpect(status().isOk()).andExpect(jsonPath("$.maxTransactionAmount").value(nullValue()))
				.andExpect(jsonPath("$.monthlyCount.limit").value(nullValue()))
				.andExpect(jsonPath("$.monthlyCount.used").value(1))
				.andExpect(jsonPath("$.monthlyCount.remaining").value(nullValue()))
				.andExpect(jsonPath("$.monthlyCount.percentUsed").value(nullValue()))
				.andExpect(jsonPath("$.monthlyAmount.limit").value(nullValue()))
				.andExpect(jsonPath("$.monthlyAmount.used").value(10.0));
	}

	@Test
	void limitsUsageIsTenantScoped() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Merchant other = merchant(ApiKeyScope.TRANSACTIONS_READ);
		seedTransaction(other, "a", "10.00", TransactionStatus.APPROVED, Instant.now());
		call(m, "/limits-usage").andExpect(jsonPath("$.monthlyCount.used").value(0))
				.andExpect(jsonPath("$.monthlyAmount.used").value(0.0));
	}

	@Test
	void everyReportRequiresAKeyAndTheTransactionsReadScope() throws Exception {
		Merchant createOnly = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		for (String path : List.of("/summary", "/timeseries", "/by-gateway", "/limits-usage")) {
			mvc.perform(get(REPORTS + path)).andExpect(status().isUnauthorized());
			call(createOnly, path).andExpect(status().isForbidden());
		}
	}

	@Test
	void invalidRangesAreProblemDetail400s() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		for (String path : List.of("/summary", "/timeseries", "/by-gateway")) {
			call(m, path + "?from=" + FEB_TO + "&to=" + FEB_FROM).andExpect(status().isBadRequest())
					.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
			call(m, path + "?from=" + FEB_FROM + "&to=" + FEB_FROM).andExpect(status().isBadRequest());
			call(m, path + "?from=" + FEB_FROM + "&to=" + FEB_FROM.plus(Duration.ofDays(366)).plusSeconds(1))
					.andExpect(status().isBadRequest());
			call(m, path + "?from=yesterday").andExpect(status().isBadRequest());
			call(m, path + "?to=nonsense").andExpect(status().isBadRequest());
		}
		call(m, "/summary?from=" + FEB_FROM + "&to=" + FEB_FROM.plus(Duration.ofDays(366))).andExpect(status().isOk());
	}

	@Test
	void invalidGranularityAndTooManyBucketsAre400() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		call(m, "/timeseries" + FEB + "&granularity=week").andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		call(m, "/timeseries" + FEB + "&granularity=").andExpect(status().isBadRequest());
		// 366 days starting at local noon touch 367 days.
		call(m, "/timeseries?from=2026-01-01T17:00:00Z&to=" + Instant.parse("2026-01-01T17:00:00Z").plus(Duration.ofDays(366)))
				.andExpect(status().isBadRequest());
		call(m, "/timeseries?from=2026-01-01T05:00:00Z&to=" + Instant.parse("2026-01-01T05:00:00Z").plus(Duration.ofDays(366)))
				.andExpect(status().isOk()).andExpect(jsonPath("$.buckets", hasSize(366)));
	}
}
