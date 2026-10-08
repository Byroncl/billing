package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * T35a: the merchant refund API, the additive refund fields and the new webhook events are documented in the merchant group only,
 * with their scopes, errors and fixed fields, and without any internal id.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RefundApiDocsTest {

	static final String CREATE = "/api/v1/merchant/transactions/{publicId}/refunds";
	static final String GET = "/api/v1/merchant/refunds/{publicId}";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString());
	}

	private static JsonNode op(JsonNode doc, String path, String method) {
		return doc.at("/paths/" + path.replace("/", "~1") + "/" + method);
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	private static void assertResponses(JsonNode op, String label, String... codes) {
		for (String code : codes) {
			assertThat(op.at("/responses/" + code).isMissingNode()).as(label + " " + code).isFalse();
		}
	}

	@Test
	void theRefundPathsLiveInTheMerchantGroupOnly() throws Exception {
		JsonNode merchant = doc("merchant");
		assertThat(names(merchant.get("paths"))).contains(CREATE, GET);
		assertThat(op(merchant, CREATE, "post").isMissingNode()).isFalse();
		assertThat(op(merchant, CREATE, "get").isMissingNode()).isFalse();
		for (String other : List.of("widget", "auth", "webhooks")) {
			assertThat(doc(other).get("paths").toString()).as(other).doesNotContain("/refunds");
		}
		// the staff refund paths (T35b) live in the admin group, never the merchant one
		assertThat(names(merchant.get("paths"))).noneMatch(p -> p.startsWith("/api/v1/admin"));
		assertThat(names(doc("admin").get("paths"))).doesNotContain(CREATE, GET);
	}

	@Test
	void createNamesItsScopeIdempotencyAndEveryError() throws Exception {
		JsonNode create = op(doc("merchant"), CREATE, "post");

		assertThat(create.at("/tags/0").asString()).isEqualTo("Refunds");
		assertThat(create.at("/security/0/ApiKeyAuth").isMissingNode()).isFalse();
		assertThat(create.at("/security/0/BearerAuth").isMissingNode()).isTrue();
		String text = create.get("description").asString();
		assertThat(text).contains("refunds:write").contains("never granted").contains("202").contains("REQUESTED")
				.contains("COMPLETED").contains("FAILED").contains("CUSTOMER_REQUEST").contains("Idempotency-Key")
				.contains("refund.completed").contains("monthly").contains("404");
		assertResponses(create, "create", "202", "400", "401", "403", "404", "409", "422", "429", "503");
		assertThat(create.at("/responses/409/description").asString()).contains("APPROVED").contains("window")
				.contains("whole amount").contains("exceeds");
		assertThat(create.at("/responses/422/description").asString()).contains("decimals").contains("Idempotency-Key");
		assertThat(create.at("/responses/202/headers/Idempotent-Replayed").isMissingNode()).isFalse();
		assertThat(create.at("/responses/202/content/application~1json/schema/$ref").asString()).endsWith("/Refund");
		boolean header = false;
		for (JsonNode p : create.get("parameters")) {
			header |= "Idempotency-Key".equals(p.get("name").asString()) && "header".equals(p.get("in").asString());
		}
		assertThat(header).isTrue();
	}

	@Test
	void theReadEndpointsNameTheirScope() throws Exception {
		JsonNode merchant = doc("merchant");
		JsonNode list = op(merchant, CREATE, "get");
		JsonNode one = op(merchant, GET, "get");
		for (JsonNode o : List.of(list, one)) {
			assertThat(o.at("/tags/0").asString()).isEqualTo("Refunds");
			assertThat(o.get("description").asString()).contains("refunds:read").contains("never granted").contains("404");
			assertThat(o.at("/security/0/ApiKeyAuth").isMissingNode()).isFalse();
			assertResponses(o, "read", "200", "400", "401", "403", "404", "429", "503");
		}
	}

	@Test
	void theRefundResourceHasOnlyTheFixedFieldsAndNeverAnInternalId() throws Exception {
		JsonNode refund = doc("merchant").at("/components/schemas/Refund");

		assertThat(names(refund.get("properties"))).containsExactlyInAnyOrder("publicId", "transactionId", "amount", "currency",
				"status", "reasonCode", "failureCode", "createdAt", "updatedAt");
		assertThat(refund.at("/properties/status/enum").toString()).contains("REQUESTED").contains("PROCESSING")
				.contains("COMPLETED").contains("FAILED");
		assertThat(refund.at("/properties/reasonCode/enum").toString()).contains("CUSTOMER_REQUEST").contains("DUPLICATE")
				.contains("FRAUD").contains("OTHER");
		assertThat(refund.at("/properties/failureCode/enum").toString()).contains("WINDOW_CLOSED").contains("PROVIDER_REJECTED");
		JsonNode request = doc("merchant").at("/components/schemas/CreateRefundRequest");
		assertThat(names(request.get("properties"))).containsExactlyInAnyOrder("amount", "reasonCode");
		assertThat(request.get("required").toString()).contains("reasonCode").doesNotContain("amount");
	}

	@Test
	void theTransactionViewsAndTheReportsDocumentTheAdditiveFields() throws Exception {
		JsonNode merchant = doc("merchant");
		JsonNode transaction = merchant.at("/components/schemas/TransactionResponse/properties");
		assertThat(names(transaction)).contains("refundedAmount", "refundableAmount", "status", "amount");
		assertThat(transaction.at("/refundableAmount/description").asString()).contains("in flight").contains("409");
		assertThat(merchant.at("/components/schemas/Summary/properties").isMissingNode()
				&& merchant.at("/components/schemas/SummaryResponse/properties/refundedAmount").isMissingNode()).isFalse();
		assertThat(merchant.at("/components/schemas/MonthlyAmountUsage/properties/refunded/description").asString())
				.contains("ORIGINAL").contains("NOT given back");
		assertThat(merchant.at("/components/schemas/MonthlyAmountUsage/properties/used/description").asString()).contains("NET");
		assertThat(merchant.at("/info/description").asString()).contains("refund.completed").contains("refund.failed")
				.contains("refunds:write").contains("not to the monthly").contains("ORIGINAL");
	}

	@Test
	void theTimelineDescriptionNoLongerPromisesAtMostFourEvents() throws Exception {
		JsonNode events = op(doc("merchant"), "/api/v1/merchant/transactions/{publicId}/events", "get");

		assertThat(events.get("description").asString()).doesNotContain("at most four").contains("REFUND_REQUESTED")
				.contains("REFUND_COMPLETED").contains("REFUND_FAILED");
	}

	@Test
	void theAdminDocsKnowTheRefundJobTypesAndTheRefundedAmount() throws Exception {
		JsonNode admin = doc("admin");
		assertThat(op(admin, "/api/v1/admin/ops/outbox/summary", "get").get("description").asString()).contains("REFUND")
				.contains("REFUND_WEBHOOK");
		assertThat(admin.at("/components/schemas/OutboxJobResponse/properties/type/description").asString())
				.contains("REFUND_WEBHOOK");
		assertThat(admin.at("/components/schemas/AdminTransactionResponse/properties/refundedAmount").isMissingNode()).isFalse();
		// the merchant refund paths are not in the admin group; the staff ones are (AdminRefundApiDocsTest)
		assertThat(names(admin.get("paths"))).noneMatch(p -> p.startsWith("/api/v1/merchant"));
		assertThat(admin.at("/components/schemas/CreateApiKeyRequest/properties/scopes/items/enum").toString())
				.contains("refunds:write").contains("refunds:read");
	}
}
