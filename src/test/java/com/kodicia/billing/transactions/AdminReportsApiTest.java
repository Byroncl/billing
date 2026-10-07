package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The cross-tenant report endpoints over the real stack with a platform token. */
@Import(AdminTokens.class)
public class AdminReportsApiTest extends AdminReportsTestSupport {

	static final String ADMIN = "/api/v1/admin/reports";
	static final String MERCHANT = "/api/v1/merchant/reports";
	static final String FEB = "?from=" + FEB_FROM + "&to=" + FEB_TO;

	@Autowired
	AdminTokens admin;

	private final ObjectMapper json = new ObjectMapper();

	private ResultActions call(String path) throws Exception {
		return mvc.perform(get(ADMIN + path).header("Authorization", admin.bearer()));
	}

	private String body(String path) throws Exception {
		return call(path).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	private String merchantBody(Merchant m, String path) throws Exception {
		return mvc.perform(get(MERCHANT + path).header(KEY_HEADER, m.apiKey())).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString();
	}

	private void assertProblem(ResultActions r, int status) throws Exception {
		r.andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(status));
	}

	// ---------------- summary / timeseries / by-gateway ----------------

	@Test
	void platformSummaryAddsUpEveryTenant() throws Exception {
		Fixture f = seedFebruary();
		call("/summary" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.from").value(FEB_FROM.toString()))
				.andExpect(jsonPath("$.to").value(FEB_TO.toString())).andExpect(jsonPath("$.approved.count").value(4))
				.andExpect(jsonPath("$.approved.amount").value(1035.5)).andExpect(jsonPath("$.declined.count").value(1))
				.andExpect(jsonPath("$.pending.amount").value(3.0)).andExpect(jsonPath("$.failed.count").value(1))
				.andExpect(jsonPath("$.totalCount").value(7)).andExpect(jsonPath("$.approvedAmount").value(1035.5))
				.andExpect(jsonPath("$.approvalRate").value(0.6667))
				.andExpect(jsonPath("$.averageApprovedTicket").value(258.88))
				.andExpect(jsonPath("$.id").doesNotExist()).andExpect(jsonPath("$.tenantId").doesNotExist());
		JsonNode a = json.readTree(merchantBody(f.m(), "/summary" + FEB));
		JsonNode b = json.readTree(merchantBody(f.other(), "/summary" + FEB));
		JsonNode platform = json.readTree(body("/summary" + FEB));
		assertThat(platform.get("totalCount").asLong()).isEqualTo(a.get("totalCount").asLong() + b.get("totalCount").asLong());
		assertThat(platform.get("approvedAmount").decimalValue())
				.isEqualByComparingTo(a.get("approvedAmount").decimalValue().add(b.get("approvedAmount").decimalValue()));
	}

	@Test
	void summaryFilteredByTenantPublicIdIsByteForByteTheMerchantReport() throws Exception {
		Fixture f = seedFebruary();
		for (Merchant m : List.of(f.m(), f.other())) {
			String pid = m.tenant().getPublicId().toString();
			assertThat(body("/summary" + FEB + "&tenantPublicId=" + pid)).isEqualTo(merchantBody(m, "/summary" + FEB));
			assertThat(body("/timeseries" + FEB + "&tenantPublicId=" + pid))
					.isEqualTo(merchantBody(m, "/timeseries" + FEB));
			assertThat(body("/timeseries" + FEB + "&granularity=month&tenantPublicId=" + pid))
					.isEqualTo(merchantBody(m, "/timeseries" + FEB + "&granularity=month"));
			assertThat(body("/by-gateway" + FEB + "&tenantPublicId=" + pid))
					.isEqualTo(merchantBody(m, "/by-gateway" + FEB));
		}
	}

	@Test
	void tenantFilteredReportsLeakNothingFromOtherTenants() throws Exception {
		Fixture f = seedFebruary();
		String other = f.other().tenant().getPublicId().toString();
		call("/summary" + FEB + "&tenantPublicId=" + other).andExpect(jsonPath("$.totalCount").value(1))
				.andExpect(jsonPath("$.approvedAmount").value(1000.0));
		call("/by-gateway" + FEB + "&tenantPublicId=" + other).andExpect(jsonPath("$.gateways", hasSize(1)))
				.andExpect(jsonPath("$.gateways[0].gatewayCode").value(f.other().code()));
		call("/timeseries" + FEB + "&tenantPublicId=" + other).andExpect(jsonPath("$.buckets[9].approvedAmount").value(1000.0))
				.andExpect(jsonPath("$.buckets[27].count").value(0));
		Merchant stranger = namedMerchant("Stranger");
		call("/summary" + FEB + "&tenantPublicId=" + stranger.tenant().getPublicId()).andExpect(status().isOk())
				.andExpect(jsonPath("$.totalCount").value(0)).andExpect(jsonPath("$.approvalRate").value(nullValue()));
	}

	@Test
	void platformTimeseriesAndByGatewayCoverAllTenants() throws Exception {
		Fixture f = seedFebruary();
		call("/timeseries" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.granularity").value("day"))
				.andExpect(jsonPath("$.buckets", hasSize(28))).andExpect(jsonPath("$.buckets[0].count").value(0))
				.andExpect(jsonPath("$.buckets[9].bucketStart").value("2026-02-10"))
				.andExpect(jsonPath("$.buckets[9].count").value(4)).andExpect(jsonPath("$.buckets[9].approvedCount").value(3))
				.andExpect(jsonPath("$.buckets[9].approvedAmount").value(1015.5))
				.andExpect(jsonPath("$.buckets[27].approvedAmount").value(20.0));
		call("/timeseries?granularity=month&from=2026-01-15T05:00:00Z&to=2026-03-15T05:00:00Z")
				.andExpect(jsonPath("$.buckets", hasSize(3))).andExpect(jsonPath("$.buckets[0].approvedAmount").value(98.0))
				.andExpect(jsonPath("$.buckets[1].approvedAmount").value(1035.5))
				.andExpect(jsonPath("$.buckets[2].approvedAmount").value(99.0));
		call("/by-gateway" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.gateways", hasSize(3)))
				.andExpect(jsonPath("$.gateways[0].id").doesNotExist());
		assertThat(f.code1()).isNotEqualTo(f.other().code());
	}

	// ---------------- by-tenant ----------------

	@Test
	void byTenantRanksWithPerStatusFiguresAndNoInternalIds() throws Exception {
		Ranking r = seedRanking();
		call("/by-tenant" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.limit").value(10))
				.andExpect(jsonPath("$.from").value(FEB_FROM.toString()))
				.andExpect(jsonPath("$.tenants", hasSize(4)))
				.andExpect(jsonPath("$.tenants[0].tenantName").value("Gamma Co"))
				.andExpect(jsonPath("$.tenants[0].tenantPublicId").value(r.gamma().tenant().getPublicId().toString()))
				.andExpect(jsonPath("$.tenants[0].tenantSlug").value(r.gamma().tenant().getSlug()))
				.andExpect(jsonPath("$.tenants[0].approvedAmount").value(70.0))
				.andExpect(jsonPath("$.tenants[0].approvalRate").value(1.0))
				.andExpect(jsonPath("$.tenants[1].tenantName").value("Alpha Co"))
				.andExpect(jsonPath("$.tenants[1].approved.count").value(2))
				.andExpect(jsonPath("$.tenants[1].approved.amount").value(50.0))
				.andExpect(jsonPath("$.tenants[1].declined.amount").value(5.0))
				.andExpect(jsonPath("$.tenants[1].totalCount").value(3))
				.andExpect(jsonPath("$.tenants[1].approvalRate").value(0.6667))
				.andExpect(jsonPath("$.tenants[2].tenantName").value("Beta Co"))
				.andExpect(jsonPath("$.tenants[3].tenantName").value("Delta Co"))
				.andExpect(jsonPath("$.tenants[3].approvalRate").value(nullValue()))
				.andExpect(jsonPath("$.tenants[3].approvedAmount").value(0.0))
				.andExpect(jsonPath("$.tenants[0].id").doesNotExist())
				.andExpect(jsonPath("$.tenants[0].tenantId").doesNotExist())
				.andExpect(jsonPath("$.tenants[0].email").doesNotExist());
	}

	@Test
	void byTenantLimitDefaultsToTenAndIsBoundedToOneToOneHundred() throws Exception {
		for (int i = 0; i < 12; i++) {
			Merchant m = namedMerchant("Bulk " + String.format("%02d", i));
			seedTransaction(m, "a", "5.00", TransactionStatus.APPROVED, Instant.parse("2026-02-10T15:00:00Z"));
		}
		call("/by-tenant" + FEB).andExpect(status().isOk()).andExpect(jsonPath("$.tenants", hasSize(10)))
				.andExpect(jsonPath("$.tenants[0].tenantName").value("Bulk 00"))
				.andExpect(jsonPath("$.tenants[9].tenantName").value("Bulk 09"));
		call("/by-tenant" + FEB + "&limit=3").andExpect(jsonPath("$.tenants", hasSize(3))).andExpect(jsonPath("$.limit").value(3));
		call("/by-tenant" + FEB + "&limit=100").andExpect(jsonPath("$.tenants", hasSize(12)));
		for (String bad : List.of("0", "101", "-1", "abc", "1.5")) {
			assertProblem(call("/by-tenant" + FEB + "&limit=" + bad), 400);
		}
	}

	// ---------------- overview ----------------

	@Test
	void overviewHasTheDocumentedShapeAndNoInternalIds() throws Exception {
		Merchant m = namedMerchant("Ov");
		seedTransaction(m, "now", "12.00", TransactionStatus.APPROVED, Instant.now());
		seedTransaction(m, "pending", "3.00", TransactionStatus.PENDING, Instant.now().minusSeconds(3600));
		String res = call("/overview").andExpect(status().isOk()).andExpect(jsonPath("$.tenants.total").isNumber())
				.andExpect(jsonPath("$.tenants.active").isNumber()).andExpect(jsonPath("$.tenants.inactive").isNumber())
				.andExpect(jsonPath("$.tenants.blocked").isNumber()).andExpect(jsonPath("$.periodStart").exists())
				.andExpect(jsonPath("$.periodEnd").exists()).andExpect(jsonPath("$.totalCount").isNumber())
				.andExpect(jsonPath("$.approvedCount").isNumber()).andExpect(jsonPath("$.approvedAmount").isNumber())
				.andExpect(jsonPath("$.todayCount").isNumber()).andExpect(jsonPath("$.todayApprovedAmount").isNumber())
				.andExpect(jsonPath("$.pendingOlderThanMinutes").isNumber())
				.andExpect(jsonPath("$.pendingThresholdMinutes").value(10)).andReturn().getResponse()
				.getContentAsString();
		JsonNode o = json.readTree(res);
		assertThat(o.at("/tenants/total").asLong()).isGreaterThanOrEqualTo(1);
		assertThat(o.get("pendingOlderThanMinutes").asLong()).isGreaterThanOrEqualTo(1);
		assertThat(o.get("approvedCount").asLong()).isGreaterThanOrEqualTo(1);
		assertThat(res).doesNotContain("\"id\"").doesNotContain("tenantId");
	}

	@Test
	void overviewTakesNoParameters() throws Exception {
		call("/overview?from=2026-01-01T00:00:00Z&to=2026-02-01T00:00:00Z").andExpect(status().isOk());
	}

	// ---------------- limits alerts ----------------

	@Test
	void limitsAlertsReturnTheTenantsAtOrAboveTheThreshold() throws Exception {
		Merchant hot = namedMerchant("Hot");
		setLimits(hot, null, 10, "100.00");
		Instant now = Instant.now();
		for (int i = 0; i < 9; i++) {
			seedTransaction(hot, "h" + i, "1.00", TransactionStatus.APPROVED, now);
		}
		Merchant cold = namedMerchant("Cold");
		setLimits(cold, null, 100, "1000.00");
		seedTransaction(cold, "c", "1.00", TransactionStatus.APPROVED, now);
		Merchant none = namedMerchant("None");
		seedTransaction(none, "n", "1.00", TransactionStatus.APPROVED, now);

		String res = call("/limits-alerts?limit=200").andExpect(status().isOk()).andExpect(jsonPath("$.threshold").value(80))
				.andExpect(jsonPath("$.periodStart").exists()).andExpect(jsonPath("$.totalAlerts").isNumber())
				.andReturn().getResponse().getContentAsString();
		JsonNode alerts = json.readTree(res).get("alerts");
		JsonNode mine = null;
		for (JsonNode a : alerts) {
			assertThat(a.get("tenantName").asString()).isNotIn("Cold", "None");
			if (a.get("tenantName").asString().equals("Hot")) {
				mine = a;
			}
		}
		assertThat(mine).isNotNull();
		assertThat(mine.get("tenantPublicId").asString()).isEqualTo(hot.tenant().getPublicId().toString());
		assertThat(mine.at("/monthlyCount/limit").asInt()).isEqualTo(10);
		assertThat(mine.at("/monthlyCount/used").asInt()).isEqualTo(9);
		assertThat(mine.at("/monthlyCount/remaining").asInt()).isEqualTo(1);
		assertThat(mine.at("/monthlyCount/percentUsed").decimalValue()).isEqualByComparingTo("90.00");
		assertThat(mine.at("/monthlyAmount/used").decimalValue()).isEqualByComparingTo("9.00");
		assertThat(mine.at("/monthlyAmount/percentUsed").decimalValue()).isEqualByComparingTo("9.00");
		assertThat(res).doesNotContain("\"id\"").doesNotContain("tenantId");
		// A threshold of 1 lets the cold tenant (1.00% used) in.
		assertThat(call("/limits-alerts?threshold=1&limit=200").andReturn().getResponse().getContentAsString())
				.contains("Cold");
	}

	@Test
	void limitsAlertsValidateThresholdAndLimit() throws Exception {
		for (String bad : List.of("threshold=0", "threshold=201", "threshold=-5", "threshold=abc", "threshold=80.5",
				"limit=0", "limit=201", "limit=x")) {
			assertProblem(call("/limits-alerts?" + bad), 400);
		}
		call("/limits-alerts?threshold=1").andExpect(status().isOk());
		call("/limits-alerts?threshold=200").andExpect(status().isOk());
	}

	// ---------------- validation / errors ----------------

	@Test
	void anUnknownTenantPublicIdIs404ProblemJson() throws Exception {
		for (String path : List.of("/summary", "/timeseries", "/by-gateway")) {
			assertProblem(call(path + FEB + "&tenantPublicId=" + java.util.UUID.randomUUID()), 404);
		}
	}

	@Test
	void aMalformedTenantPublicIdIs400() throws Exception {
		for (String path : List.of("/summary", "/timeseries", "/by-gateway")) {
			assertProblem(call(path + "?tenantPublicId=not-a-uuid"), 400);
			assertProblem(call(path + "?tenantPublicId=1"), 400);
		}
	}

	@Test
	void rangeAndGranularityValidationMatchesTheMerchantReports() throws Exception {
		for (String path : List.of("/summary", "/timeseries", "/by-gateway", "/by-tenant")) {
			assertProblem(call(path + "?from=" + FEB_TO + "&to=" + FEB_FROM), 400);
			assertProblem(call(path + "?from=" + FEB_FROM + "&to=" + FEB_FROM), 400);
			assertProblem(call(path + "?from=2025-01-01T00:00:00Z&to=2026-03-01T00:00:00Z"), 400);
			assertProblem(call(path + "?from=yesterday"), 400);
		}
		assertProblem(call("/timeseries" + FEB + "&granularity=week"), 400);
		call("/timeseries" + FEB + "&granularity=MONTH").andExpect(status().isOk());
		call("/summary?from=2025-02-28T05:00:00Z&to=2026-03-01T05:00:00Z").andExpect(status().isOk());
	}

	@Test
	void summaryDefaultsToTheCurrentMonthInGuayaquil() throws Exception {
		Merchant m = namedMerchant("Now");
		seedTransaction(m, "now", "12.00", TransactionStatus.APPROVED, Instant.now());
		seedTransaction(m, "old", "50.00", TransactionStatus.APPROVED, Instant.now().minus(java.time.Duration.ofDays(40)));
		call("/summary?tenantPublicId=" + m.tenant().getPublicId()).andExpect(jsonPath("$.totalCount").value(1))
				.andExpect(jsonPath("$.approvedAmount").value(12.0));
	}

	@Test
	void writeMethodsAreNotMapped() throws Exception {
		for (String path : List.of("/summary", "/timeseries", "/by-gateway", "/by-tenant", "/overview", "/limits-alerts")) {
			mvc.perform(post(ADMIN + path).header("Authorization", admin.bearer())).andExpect(status().isMethodNotAllowed());
		}
	}
}
