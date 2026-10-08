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

/** The merchant timeline and the admin transaction views are documented in their own group, without leaks. */
@SpringBootTest
@AutoConfigureMockMvc
class TransactionViewsApiDocsTest {

	static final String EVENTS = "/api/v1/merchant/transactions/{publicId}/events";
	static final String LIST = "/api/v1/admin/transactions";
	static final String DETAIL = "/api/v1/admin/transactions/{publicId}";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString());
	}

	private static String pointer(String path) {
		return "/paths/" + path.replace("/", "~1");
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	@Test
	void theNewPathsLiveInTheirGroupOnly() throws Exception {
		assertThat(names(doc("merchant").get("paths"))).contains(EVENTS).noneMatch(p -> p.startsWith("/api/v1/admin"));
		assertThat(names(doc("admin").get("paths"))).contains(LIST, DETAIL).doesNotContain(EVENTS);
		for (String other : List.of("merchant", "widget", "auth")) {
			assertThat(doc(other).get("paths").toString()).doesNotContain(LIST);
		}
		assertThat(doc("widget").get("paths").toString()).doesNotContain("/events");
		assertThat(doc("auth").get("paths").toString()).doesNotContain("/events");
	}

	@Test
	void theMerchantTimelineIsDocumentedWithItsErrors() throws Exception {
		JsonNode op = doc("merchant").at(pointer(EVENTS) + "/get");
		assertThat(op.isMissingNode()).isFalse();
		assertThat(op.at("/tags/0").asString()).isEqualTo("Transactions");
		assertThat(op.get("summary").asString()).isNotBlank();
		assertThat(op.get("description").asString()).contains("transactions:read").contains("occurredAt");
		assertThat(op.at("/security/0/ApiKeyAuth").isMissingNode()).isFalse();
		assertThat(op.at("/parameters/0/name").asString()).isEqualTo("publicId");
		assertThat(op.at("/parameters/0/description").asString()).isNotBlank();
		assertThat(op.at("/responses/200/content/*~1*/schema/$ref").asString()).endsWith("/TransactionEventsResponse");
		for (String code : List.of("400", "401", "403", "404", "503")) {
			assertThat(op.at("/responses/" + code).isMissingNode()).as(code).isFalse();
		}
		assertThat(op.at("/responses/409").isMissingNode()).isTrue();
	}

	@Test
	void theAdminViewsAreDocumentedWithTheirParametersAndErrors() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode list = admin.at(pointer(LIST) + "/get");
		JsonNode detail = admin.at(pointer(DETAIL) + "/get");
		for (JsonNode op : List.of(list, detail)) {
			assertThat(op.isMissingNode()).isFalse();
			assertThat(op.at("/tags/0").asString()).isEqualTo("Admin transactions");
			assertThat(op.get("summary").asString()).isNotBlank();
			assertThat(op.get("description").asString()).isNotBlank();
			assertThat(op.at("/security/0/BearerAuth").isMissingNode()).isFalse();
			assertThat(op.at("/security/0/ApiKeyAuth").isMissingNode()).isTrue();
			for (String code : List.of("200", "400", "401", "403", "404", "503")) {
				assertThat(op.at("/responses/" + code).isMissingNode()).as(code).isFalse();
			}
			op.path("parameters").forEach(p -> assertThat(p.path("description").asString()).as(p.get("name").asString())
					.isNotBlank());
		}
		List<String> params = new ArrayList<>();
		list.path("parameters").forEach(p -> params.add(p.get("name").asString()));
		assertThat(params).containsExactlyInAnyOrder("tenantPublicId", "status", "gatewayCode", "externalId",
				"createdFrom", "createdTo", "page", "size", "sort");
		assertThat(list.at("/responses/200/content/*~1*/schema/$ref").asString()).contains("AdminTransactionResponse");
		assertThat(detail.at("/responses/200/content/*~1*/schema/$ref").asString())
				.endsWith("/AdminTransactionDetailResponse");
		assertThat(list.get("description").asString()).contains("createdAt").contains("amount").contains("status")
				.contains("hasPaymentLink");
	}

	@Test
	void theResponseSchemasListTheFieldsAndNeverTheLinkOrInternalIds() throws Exception {
		JsonNode adminSchemas = doc("admin").at("/components/schemas");
		List<String> item = names(adminSchemas.at("/AdminTransactionResponse/properties"));
		assertThat(item).containsExactlyInAnyOrder("publicId", "checkoutSessionPublicId", "tenantPublicId", "tenantName",
				"tenantSlug", "externalId", "amount", "currency", "description", "gatewayCode", "status", "gatewayReference",
				"hasPaymentLink", "createdAt", "updatedAt", "refundedAmount");
		List<String> detail = names(adminSchemas.at("/AdminTransactionDetailResponse/properties"));
		assertThat(detail).containsAll(item).contains("events").hasSize(item.size() + 1);
		for (String schema : List.of("AdminTransactionResponse", "AdminTransactionDetailResponse")) {
			adminSchemas.at("/" + schema + "/properties").propertyNames().forEach(p -> assertThat(
					adminSchemas.at("/" + schema + "/properties/" + p + "/description").asString())
					.as(schema + "." + p).isNotBlank());
			assertThat(adminSchemas.at("/" + schema + "/description").asString()).as(schema).isNotBlank();
		}
		assertThat(adminSchemas.at("/AdminTransactionResponse/properties/hasPaymentLink/description").asString())
				.containsIgnoringCase("never");
		assertThat(adminSchemas.at("/AdminTransactionResponse/properties/amount/example").isMissingNode()).isFalse();

		for (String group : List.of("admin", "merchant")) {
			JsonNode events = doc(group).at("/components/schemas/TransactionEventResponse/properties");
			assertThat(names(events)).as(group).containsExactlyInAnyOrder("fromStatus", "toStatus", "eventType",
					"reasonCode", "source", "providerStatus", "occurredAt");
			events.propertyNames().forEach(p -> assertThat(events.get(p).path("description").asString())
					.as(group + " " + p).isNotBlank());
		}
		assertThat(names(doc("merchant").at("/components/schemas/TransactionEventsResponse/properties")))
				.containsExactlyInAnyOrder("transactionId", "events");
	}

	@Test
	void noSchemaOfAnyGroupExposesAPaymentUrlClientReferenceOrMetadataOnTheAdminTypes() throws Exception {
		for (String group : List.of("admin", "merchant", "widget", "auth")) {
			JsonNode schemas = doc(group).at("/components/schemas");
			schemas.propertyNames().forEach(name -> {
				JsonNode props = schemas.get(name).path("properties");
				for (String forbidden : List.of("paymentUrl", "payment_url", "gatewayClientRef", "clientRef",
						"client_ref", "id", "tenantId", "tenantGatewayId", "checkoutSessionId")) {
					assertThat(props.has(forbidden)).as(group + " " + name + "." + forbidden).isFalse();
				}
				if (name.startsWith("AdminTransaction") || name.startsWith("TransactionEvent")) {
					assertThat(props.has("metadata")).as(name + ".metadata").isFalse();
					assertThat(props.has("url")).as(name + ".url").isFalse();
				}
			});
		}
	}

	@Test
	void examplesInTheNewSchemasAreFake() throws Exception {
		String admin = doc("admin").at("/components/schemas/AdminTransactionResponse").toString();
		assertThat(admin).doesNotContain("http").doesNotContainPattern("kod_(live|test)_[A-Za-z0-9]{16,}");
		assertThat(admin).containsIgnoringCase("example");
	}
}
