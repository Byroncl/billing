package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.reports.domain.GatewaySummary;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.domain.TenantSummary;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionReportRepository.TenantRankRow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The report buckets of the finer status model, in the merchant AND the admin reports: {@code pending} is every in-flight
 * state, {@code canceled} and {@code expired} are new additive buckets, and {@code approvalRate} stays approved /
 * (approved + declined + failed).
 */
@Import(AdminTokens.class)
public class ReportStatusBucketsTest extends AdminReportsTestSupport {

	static final String FEB = "?from=" + FEB_FROM + "&to=" + FEB_TO;
	static final Instant IN = Instant.parse("2026-02-10T15:00:00Z");

	@Autowired
	AdminTokens admin;

	private final ObjectMapper json = new ObjectMapper();

	/**
	 * <pre>
	 * m, gateway 1: APPROVED 10.00, DECLINED 4.00, CANCELED 3.00 + 2.00, EXPIRED 6.00, FAILED 5.00,
	 *               PENDING 1.00, QUEUED 1.50, AWAITING_PAYMENT 2.50
	 * m, gateway 2: EXPIRED 9.00, CANCELED 1.00
	 * other:        APPROVED 100.00, CANCELED 7.00, EXPIRED 8.00
	 * </pre>
	 */
	record World(Merchant m, Gateway second, Merchant other) {
	}

	private World seed() {
		Merchant m = namedMerchant("Mercury Co");
		Merchant other = namedMerchant("Other Co");
		Gateway second = newGateway();
		TenantGateway tg2 = enable(m.tenant(), second);
		seedTransaction(m, "a", "10.00", TransactionStatus.APPROVED, IN);
		seedTransaction(m, "d", "4.00", TransactionStatus.DECLINED, IN);
		seedTransaction(m, "c1", "3.00", TransactionStatus.CANCELED, IN);
		seedTransaction(m, "c2", "2.00", TransactionStatus.CANCELED, IN);
		seedTransaction(m, "e", "6.00", TransactionStatus.EXPIRED, IN);
		seedTransaction(m, "f", "5.00", TransactionStatus.FAILED, IN);
		seedTransaction(m, "p", "1.00", TransactionStatus.PENDING, IN);
		seedTransaction(m, "q", "1.50", TransactionStatus.QUEUED, IN);
		seedTransaction(m, "w", "2.50", TransactionStatus.AWAITING_PAYMENT, IN);
		seedTransaction(m.tenant(), tg2, "e2", "9.00", TransactionStatus.EXPIRED, IN);
		seedTransaction(m.tenant(), tg2, "c3", "1.00", TransactionStatus.CANCELED, IN);
		seedTransaction(other, "oa", "100.00", TransactionStatus.APPROVED, IN);
		seedTransaction(other, "oc", "7.00", TransactionStatus.CANCELED, IN);
		seedTransaction(other, "oe", "8.00", TransactionStatus.EXPIRED, IN);
		return new World(m, second, other);
	}

	private static void assertBucket(JsonNode node, String name, long count, String amount) {
		assertThat(node.has(name)).as(name + " present").isTrue();
		assertThat(node.get(name).get("count").asLong()).as(name + ".count").isEqualTo(count);
		assertThat(node.get(name).get("amount").decimalValue()).as(name + ".amount").isEqualByComparingTo(amount);
	}

	private JsonNode merchantJson(Merchant m, String path) throws Exception {
		return json.readTree(mvc.perform(get("/api/v1/merchant/reports" + path).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
	}

	private JsonNode adminJson(String path) throws Exception {
		return json.readTree(mvc.perform(get("/api/v1/admin/reports" + path).header("Authorization", admin.bearer()))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
	}

	private static JsonNode byField(JsonNode array, String field, String value) {
		for (JsonNode n : array) {
			if (value.equals(n.get(field).asString())) {
				return n;
			}
		}
		throw new AssertionError("no element with " + field + "=" + value);
	}

	// ---------------- merchant ----------------

	@Test
	void merchantSummaryHasTheNewBucketsAndTheInFlightPending() throws Exception {
		World w = seed();
		JsonNode s = merchantJson(w.m(), "/summary" + FEB);

		assertBucket(s, "pending", 3, "5.00");
		assertBucket(s, "approved", 1, "10.00");
		assertBucket(s, "declined", 1, "4.00");
		assertBucket(s, "failed", 1, "5.00");
		assertBucket(s, "canceled", 3, "6.00");
		assertBucket(s, "expired", 2, "15.00");
		assertThat(s.get("totalCount").asLong()).isEqualTo(11);
		assertThat(s.get("approvedAmount").decimalValue()).isEqualByComparingTo("10.00");
		// approved / (approved + declined + failed) = 1 / 3: canceled, expired and in-flight stay out of the rate.
		assertThat(s.get("approvalRate").decimalValue()).isEqualByComparingTo("0.3333");
		assertThat(s.get("averageApprovedTicket").decimalValue()).isEqualByComparingTo("10.00");
	}

	@Test
	void everyExistingSummaryFieldKeepsItsNameAndTheNewOnesAreAdditive() throws Exception {
		World w = seed();
		List<String> names = new ArrayList<>();
		merchantJson(w.m(), "/summary" + FEB).propertyNames().forEach(names::add);
		assertThat(names).containsExactly("from", "to", "pending", "approved", "declined", "failed", "canceled",
				"expired", "totalCount", "approvedAmount", "approvalRate", "averageApprovedTicket", "refundedAmount");
	}

	@Test
	void aTenantWithOnlyCanceledAndExpiredPaymentsHasNoApprovalRate() throws Exception {
		Merchant m = namedMerchant("Quiet Co");
		seedTransaction(m, "c", "3.00", TransactionStatus.CANCELED, IN);
		seedTransaction(m, "e", "6.00", TransactionStatus.EXPIRED, IN);
		JsonNode s = merchantJson(m, "/summary" + FEB);
		assertThat(s.get("approvalRate").isNull()).isTrue();
		assertBucket(s, "canceled", 1, "3.00");
		assertBucket(s, "expired", 1, "6.00");
		assertThat(s.get("totalCount").asLong()).isEqualTo(2);
	}

	@Test
	void merchantByGatewayCarriesTheNewBucketsPerGateway() throws Exception {
		World w = seed();
		JsonNode gateways = merchantJson(w.m(), "/by-gateway" + FEB).get("gateways");
		JsonNode first = byField(gateways, "gatewayCode", w.m().code());
		JsonNode second = byField(gateways, "gatewayCode", w.second().getCode());

		assertBucket(first, "pending", 3, "5.00");
		assertBucket(first, "canceled", 2, "5.00");
		assertBucket(first, "expired", 1, "6.00");
		assertBucket(second, "pending", 0, "0.00");
		assertBucket(second, "canceled", 1, "1.00");
		assertBucket(second, "expired", 1, "9.00");
		assertThat(second.get("approvalRate").isNull()).isTrue();
		assertThat(first.get("approvalRate").decimalValue()).isEqualByComparingTo("0.3333");
	}

	@Test
	void theTimeseriesKeepsItsFieldsAndCountsEveryStatusInTheTotal() throws Exception {
		World w = seed();
		JsonNode buckets = merchantJson(w.m(), "/timeseries" + FEB + "&granularity=day").get("buckets");
		JsonNode day = byField(buckets, "bucketStart", "2026-02-10");
		List<String> names = new ArrayList<>();
		day.propertyNames().forEach(names::add);
		assertThat(names).containsExactly("bucketStart", "count", "approvedCount", "approvedAmount");
		assertThat(day.get("count").asLong()).isEqualTo(11);
		assertThat(day.get("approvedCount").asLong()).isEqualTo(1);
		assertThat(day.get("approvedAmount").decimalValue()).isEqualByComparingTo("10.00");
	}

	@Test
	void theServiceSummaryExposesTheBuckets() {
		World w = seed();
		Summary s = merchantService().summary(w.m().tenant().getId(), new ReportRange(FEB_FROM, FEB_TO));
		assertThat(s.pending().count()).isEqualTo(3);
		assertThat(s.canceled().count()).isEqualTo(3);
		assertThat(s.canceled().amount()).isEqualByComparingTo("6.00");
		assertThat(s.expired().count()).isEqualTo(2);
		assertThat(s.expired().amount()).isEqualByComparingTo("15.00");
		assertThat(s.totalCount()).isEqualTo(11);
	}

	// ---------------- admin ----------------

	@Test
	void adminSummaryAddsUpEveryTenantIncludingTheNewBuckets() throws Exception {
		World w = seed();
		JsonNode s = adminJson("/summary" + FEB + "&tenantPublicId=" + w.m().tenant().getPublicId());
		assertBucket(s, "pending", 3, "5.00");
		assertBucket(s, "canceled", 3, "6.00");
		assertBucket(s, "expired", 2, "15.00");
		JsonNode platform = adminJson("/summary" + FEB);
		assertThat(platform.get("canceled").get("count").asLong()).isEqualTo(4);
		assertThat(platform.get("canceled").get("amount").decimalValue()).isEqualByComparingTo("13.00");
		assertThat(platform.get("expired").get("count").asLong()).isEqualTo(3);
		assertThat(platform.get("expired").get("amount").decimalValue()).isEqualByComparingTo("23.00");
		assertThat(platform.get("pending").get("count").asLong()).isEqualTo(3);
		// 2 approved / (2 approved + 1 declined + 1 failed)
		assertThat(platform.get("approvalRate").decimalValue()).isEqualByComparingTo("0.5000");
		List<String> names = new ArrayList<>();
		platform.propertyNames().forEach(names::add);
		assertThat(names).containsExactly("from", "to", "pending", "approved", "declined", "failed", "canceled",
				"expired", "totalCount", "approvedAmount", "approvalRate", "averageApprovedTicket", "refundedAmount");
	}

	@Test
	void adminByGatewayCarriesTheNewBuckets() throws Exception {
		World w = seed();
		JsonNode gateways = adminJson("/by-gateway" + FEB + "&tenantPublicId=" + w.m().tenant().getPublicId())
				.get("gateways");
		JsonNode second = byField(gateways, "gatewayCode", w.second().getCode());
		assertBucket(second, "canceled", 1, "1.00");
		assertBucket(second, "expired", 1, "9.00");
		JsonNode all = adminJson("/by-gateway" + FEB).get("gateways");
		assertBucket(byField(all, "gatewayCode", w.m().code()), "pending", 3, "5.00");
		assertBucket(byField(all, "gatewayCode", w.second().getCode()), "expired", 1, "9.00");
	}

	@Test
	void adminByTenantCarriesTheNewBucketsAndRanksByApprovedAmountAsBefore() throws Exception {
		World w = seed();
		JsonNode tenants = adminJson("/by-tenant" + FEB).get("tenants");
		JsonNode mercury = byField(tenants, "tenantName", "Mercury Co");
		JsonNode other = byField(tenants, "tenantName", "Other Co");

		assertThat(tenants.get(0).get("tenantName").asString()).as("rank by approved amount").isEqualTo("Other Co");
		assertBucket(mercury, "pending", 3, "5.00");
		assertBucket(mercury, "approved", 1, "10.00");
		assertBucket(mercury, "declined", 1, "4.00");
		assertBucket(mercury, "failed", 1, "5.00");
		assertBucket(mercury, "canceled", 3, "6.00");
		assertBucket(mercury, "expired", 2, "15.00");
		assertThat(mercury.get("totalCount").asLong()).isEqualTo(11);
		assertThat(mercury.get("approvalRate").decimalValue()).isEqualByComparingTo("0.3333");
		assertBucket(other, "canceled", 1, "7.00");
		assertBucket(other, "expired", 1, "8.00");
		assertThat(other.get("approvalRate").decimalValue()).isEqualByComparingTo("1.0000");
		List<String> names = new ArrayList<>();
		mercury.propertyNames().forEach(names::add);
		assertThat(names).containsExactly("tenantPublicId", "tenantName", "tenantSlug", "pending", "approved",
				"declined", "failed", "canceled", "expired", "totalCount", "approvedAmount", "approvalRate", "refundedAmount");
	}

	@Test
	void theAdminServiceAndRepositoryExposeTheBucketsToo() {
		World w = seed();
		ReportRange feb = new ReportRange(FEB_FROM, FEB_TO);

		List<TenantSummary> ranking = adminService().byTenant(feb, 10);
		TenantSummary mercury = ranking.stream().filter(t -> t.tenantName().equals("Mercury Co")).findFirst()
				.orElseThrow();
		assertThat(mercury.summary().pending().count()).isEqualTo(3);
		assertThat(mercury.summary().canceled().count()).isEqualTo(3);
		assertThat(mercury.summary().expired().amount()).isEqualByComparingTo("15.00");

		TenantRankRow row = reportRepository.rankTenants(FEB_FROM, FEB_TO, 10).stream()
				.filter(r -> r.name().equals("Mercury Co")).findFirst().orElseThrow();
		assertThat(row.pending().count()).isEqualTo(3);
		assertThat(row.canceled().count()).isEqualTo(3);
		assertThat(row.expired().count()).isEqualTo(2);

		List<GatewaySummary> byGateway = adminService().byGateway(w.m().tenant().getPublicId(), feb);
		assertThat(byGateway).hasSize(2);
		assertThat(byGateway).allSatisfy(g -> assertThat(g.summary().canceled()).isNotNull());
	}
}
