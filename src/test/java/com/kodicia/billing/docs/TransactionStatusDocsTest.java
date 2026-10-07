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

/** The finer status model is documented: the eight statuses, the five webhook types and the new report buckets. */
@SpringBootTest
@AutoConfigureMockMvc
class TransactionStatusDocsTest {

	private static final List<String> STATUSES = List.of("PENDING", "QUEUED", "AWAITING_PAYMENT", "APPROVED",
			"DECLINED", "CANCELED", "EXPIRED", "FAILED");
	private static final List<String> WEBHOOKS = List.of("transaction.approved", "transaction.declined",
			"transaction.canceled", "transaction.expired", "transaction.failed");

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString());
	}

	/** Every {@code enum} array of the document that lists statuses (it contains APPROVED and PENDING). */
	private static void statusEnums(JsonNode node, List<List<String>> found) {
		if (node.isObject()) {
			node.propertyNames().forEach(name -> {
				JsonNode value = node.get(name);
				if (name.equals("enum") && value.isArray()) {
					List<String> values = new ArrayList<>();
					value.forEach(v -> values.add(v.asString()));
					if (values.contains("APPROVED") && values.contains("PENDING")) {
						found.add(values);
					}
				}
				else {
					statusEnums(value, found);
				}
			});
		}
		else if (node.isArray()) {
			node.forEach(child -> statusEnums(child, found));
		}
	}

	private List<List<String>> statusEnums(String group) throws Exception {
		List<List<String>> found = new ArrayList<>();
		statusEnums(doc(group), found);
		return found;
	}

	@Test
	void everyStatusEnumOfTheMerchantApiListsAllEightStatuses() throws Exception {
		List<List<String>> enums = statusEnums("merchant");
		assertThat(enums).as("transaction status enums in the merchant document").isNotEmpty();
		assertThat(enums).allSatisfy(values -> assertThat(values).containsExactlyInAnyOrderElementsOf(STATUSES));
	}

	@Test
	void theWidgetResultStatusEnumListsAllEightStatuses() throws Exception {
		List<List<String>> enums = statusEnums("widget");
		assertThat(enums).isNotEmpty();
		assertThat(enums).allSatisfy(values -> assertThat(values).containsExactlyInAnyOrderElementsOf(STATUSES));
	}

	@Test
	void theMerchantIntroExplainsTheStatusesAndTheWebhookTypes() throws Exception {
		String intro = doc("merchant").at("/info/description").asString();
		for (String status : STATUSES) {
			assertThat(intro).as(status).contains("`" + status + "`");
		}
		for (String type : WEBHOOKS) {
			assertThat(intro).as(type).contains("`" + type + "`");
		}
		assertThat(intro).contains("in-flight").contains("approved + declined + failed");
	}

	@Test
	void theWidgetOperationsTellTheWidgetWhichStatusesMeanKeepPolling() throws Exception {
		JsonNode widget = doc("widget");
		String result = widget.at("/paths/~1api~1v1~1checkout~1session~1result/get/description").asString();
		assertThat(result).contains("AWAITING_PAYMENT").contains("CANCELED").contains("EXPIRED");
		String pay = widget.at("/paths/~1api~1v1~1checkout~1session~1pay/post/description").asString();
		assertThat(pay).contains("PENDING");
	}

	@Test
	void theListFilterDescribesEveryStatus() throws Exception {
		JsonNode merchant = doc("merchant");
		JsonNode params = merchant.at("/paths/~1api~1v1~1merchant~1transactions/get/parameters");
		JsonNode statusParam = null;
		for (JsonNode p : params) {
			if ("status".equals(p.get("name").asString())) {
				statusParam = p;
			}
		}
		assertThat(statusParam).isNotNull();
		assertThat(statusParam.at("/description").asString()).contains("AWAITING_PAYMENT").contains("EXPIRED");
	}

	@Test
	void theReportSchemasHaveTheCanceledAndExpiredBucketsInTheMerchantAndAdminDocuments() throws Exception {
		for (String group : List.of("merchant", "admin")) {
			JsonNode schemas = doc(group).at("/components/schemas");
			// The per-tenant ranking exists only in the admin API.
			List<String> expected = group.equals("admin") ? List.of("SummaryResponse", "TenantRanking")
					: List.of("SummaryResponse", "GatewaySummary");
			if (group.equals("admin")) {
				// "GatewaySummary" is also the name of an unrelated admin schema: check the ranking only.
				expected = List.of("SummaryResponse", "TenantRanking");
			}
			for (String schema : expected) {
				JsonNode props = schemas.at("/" + schema + "/properties");
				assertThat(props.isMissingNode()).as(group + " documents " + schema).isFalse();
				assertThat(props.has("pending")).as(group + " " + schema + ".pending").isTrue();
				assertThat(props.has("canceled")).as(group + " " + schema + ".canceled").isTrue();
				assertThat(props.has("expired")).as(group + " " + schema + ".expired").isTrue();
			}
		}
	}
}
