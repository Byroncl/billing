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
 * T35b: the staff refund endpoints are documented in the admin group only, each with its required permission (generated from
 * {@code @RequiresPermission}), its errors, its audit rule and a response that never holds an internal id.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminRefundApiDocsTest {

	static final String CREATE = "/api/v1/admin/transactions/{publicId}/refunds";
	static final String LIST = "/api/v1/admin/refunds";
	static final String GET = "/api/v1/admin/refunds/{publicId}";
	static final String EXTENSION = "x-required-permission";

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
	void theStaffPathsLiveInTheAdminGroupOnlyWithTheirRequiredPermission() throws Exception {
		JsonNode admin = doc("admin");

		assertThat(names(admin.get("paths"))).contains(CREATE, LIST, GET);
		assertThat(op(admin, CREATE, "post").get(EXTENSION).asString()).isEqualTo("refunds:write");
		assertThat(op(admin, LIST, "get").get(EXTENSION).asString()).isEqualTo("refunds:read");
		assertThat(op(admin, GET, "get").get(EXTENSION).asString()).isEqualTo("refunds:read");
		for (String other : List.of("merchant", "widget", "auth", "webhooks")) {
			assertThat(names(doc(other).get("paths"))).as(other).doesNotContain(CREATE, LIST, GET);
		}
	}

	@Test
	void everyOperationIsBearerSecuredTaggedAndListsItsErrors() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode create = op(admin, CREATE, "post");
		JsonNode list = op(admin, LIST, "get");
		JsonNode one = op(admin, GET, "get");

		for (JsonNode o : List.of(create, list, one)) {
			assertThat(o.at("/tags/0").asString()).isEqualTo("Admin refunds");
			assertThat(o.get("summary").asString()).isNotBlank();
			assertThat(o.at("/security/0/BearerAuth").isMissingNode()).isFalse();
			assertThat(o.at("/security/0/ApiKeyAuth").isMissingNode()).isTrue();
			assertThat(o.at("/responses/403/content/application~1problem+json/schema/$ref").asString())
					.isEqualTo("#/components/schemas/PermissionDenied");
		}
		assertResponses(create, "create", "202", "400", "401", "403", "404", "409", "422", "429", "503");
		assertResponses(list, "list", "200", "400", "401", "403", "404", "429", "503");
		assertResponses(one, "get", "200", "400", "401", "403", "404", "429", "503");
		assertThat(create.at("/responses/202/headers/Idempotent-Replayed").isMissingNode()).isFalse();
		assertThat(create.at("/responses/202/content/application~1json/schema/$ref").asString()).endsWith("/AdminRefund");
		assertThat(create.at("/responses/409/description").asString()).contains("APPROVED").contains("window")
				.contains("exceeds");
		boolean header = false;
		for (JsonNode p : create.get("parameters")) {
			header |= "Idempotency-Key".equals(p.get("name").asString()) && "header".equals(p.get("in").asString());
		}
		assertThat(header).isTrue();
	}

	@Test
	void theDescriptionsStateTheAuditRuleThePerUserIdempotencyAndTheRefundRules() throws Exception {
		JsonNode admin = doc("admin");

		String create = op(admin, CREATE, "post").get("description").asString();
		assertThat(create).contains("refunds:write").contains("REFUND_REQUEST").contains("audit").contains("replay")
				.contains("platform user").contains("202").contains("REQUESTED").contains("Idempotency-Key")
				.contains("CUSTOMER_REQUEST").contains("any tenant");
		String list = op(admin, LIST, "get").get("description").asString();
		assertThat(list).contains("refunds:read").contains("tenantPublicId").contains("createdFrom").contains("createdAt")
				.contains("100");
		assertThat(op(admin, GET, "get").get("description").asString()).contains("refunds:read").contains("404");
		String parameters = op(admin, LIST, "get").get("parameters").toString();
		assertThat(parameters).contains("tenantPublicId").contains("status").contains("createdFrom").contains("createdTo")
				.contains("page").contains("size").contains("sort");
	}

	@Test
	void theStaffRefundResourceHasTheMerchantFieldsPlusTheTenantAndNeverAnInternalId() throws Exception {
		JsonNode schema = doc("admin").at("/components/schemas/AdminRefund");

		assertThat(names(schema.get("properties"))).containsExactlyInAnyOrder("publicId", "transactionId", "amount", "currency",
				"status", "reasonCode", "failureCode", "createdAt", "updatedAt", "tenantPublicId", "tenantName", "tenantSlug",
				"requestedByKind");
		schema.get("properties").propertyNames().forEach(p -> assertThat(schema.at("/properties/" + p + "/description").asString())
				.as(p).isNotBlank());
		assertThat(schema.at("/properties/requestedByKind/enum").toString()).contains("API_KEY").contains("PLATFORM_USER");
		for (String forbidden : List.of("id", "tenantId", "requestedById", "idempotencyKey", "requestHash")) {
			assertThat(schema.at("/properties/" + forbidden).isMissingNode()).as(forbidden).isTrue();
		}
		JsonNode request = doc("admin").at("/components/schemas/CreateRefundRequest");
		assertThat(names(request.get("properties"))).containsExactlyInAnyOrder("amount", "reasonCode");
	}

	@Test
	void theAuditDocumentationNamesTheNewAction() throws Exception {
		JsonNode audit = op(doc("admin"), "/api/v1/admin/ops/audit", "get");

		assertThat(audit.toString()).contains("REFUND_REQUEST");
		assertThat(doc("admin").at("/components/schemas/AuditEntryResponse/properties/action/description").asString())
				.contains("REFUND_REQUEST");
	}
}
