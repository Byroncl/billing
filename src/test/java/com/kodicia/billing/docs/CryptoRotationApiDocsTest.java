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

/** The key rotation endpoints are documented in the admin group only, with fake examples and no secret-bearing field. */
@SpringBootTest
@AutoConfigureMockMvc
class CryptoRotationApiDocsTest {

	static final String STATUS = "/api/v1/admin/crypto/status";
	static final String REENCRYPT = "/api/v1/admin/crypto/reencrypt";
	static final String CANCEL = "/api/v1/admin/crypto/reencrypt/cancel";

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

	@Test
	void theThreeEndpointsLiveInTheAdminGroupOnly() throws Exception {
		List<String> admin = new ArrayList<>();
		doc("admin").get("paths").propertyNames().forEach(admin::add);
		assertThat(admin).contains(STATUS, REENCRYPT, CANCEL);
		for (String other : List.of("merchant", "widget", "auth", "webhooks")) {
			assertThat(doc(other).get("paths").toString()).doesNotContain("/crypto");
		}
	}

	@Test
	void everyOperationIsTaggedDescribedSecuredAndListsItsErrorResponses() throws Exception {
		JsonNode admin = doc("admin");
		for (String[] endpoint : new String[][] { { STATUS, "get" }, { REENCRYPT, "post" }, { CANCEL, "post" } }) {
			JsonNode op = admin.at(pointer(endpoint[0]) + "/" + endpoint[1]);
			String name = endpoint[1] + " " + endpoint[0];
			assertThat(op.isMissingNode()).as(name).isFalse();
			assertThat(op.at("/tags/0").asString()).as(name).isEqualTo("Admin crypto");
			assertThat(op.get("summary").asString()).as(name).isNotBlank();
			assertThat(op.get("description").asString()).as(name).isNotBlank();
			assertThat(op.at("/security/0/BearerAuth").isMissingNode()).as(name).isFalse();
			for (String code : List.of("401", "403", "429", "503")) {
				assertThat(op.at("/responses/" + code).isMissingNode()).as(name + " " + code).isFalse();
			}
		}
		JsonNode reencrypt = admin.at(pointer(REENCRYPT) + "/post/responses");
		for (String code : List.of("202", "400", "409", "422")) {
			assertThat(reencrypt.at("/" + code).isMissingNode()).as("reencrypt " + code).isFalse();
		}
		JsonNode cancel = admin.at(pointer(CANCEL) + "/post/responses");
		assertThat(cancel.at("/200").isMissingNode()).isFalse();
		assertThat(cancel.at("/409").isMissingNode()).isFalse();
		assertThat(admin.at(pointer(STATUS) + "/get/responses/200").isMissingNode()).isFalse();
	}

	@Test
	void theStartParametersAreDocumentedWithTheirBounds() throws Exception {
		JsonNode params = doc("admin").at(pointer(REENCRYPT) + "/post/parameters");
		List<String> names = new ArrayList<>();
		params.forEach(p -> names.add(p.get("name").asString()));
		assertThat(names).containsExactlyInAnyOrder("dryRun", "batchSize");
		params.forEach(p -> assertThat(p.path("description").asString()).as(p.get("name").asString()).isNotBlank());
		String batch = params.toString();
		assertThat(batch).contains("200").contains("1000");
	}

	@Test
	void theSchemasHaveExamplesAndNeverACiphertextKeyPlaintextOrInternalIdField() throws Exception {
		JsonNode schemas = doc("admin").at("/components/schemas");
		for (String name : List.of("CryptoStatusResponse", "RotationRunResponse", "CryptoColumnStatus",
				"CryptoColumnProgress")) {
			JsonNode schema = schemas.at("/" + name);
			assertThat(schema.isMissingNode()).as(name).isFalse();
			assertThat(schema.at("/description").asString()).as(name).isNotBlank();
			schema.at("/properties").propertyNames().forEach(field -> {
				assertThat(field.toLowerCase()).as(name + "." + field)
						.doesNotContain("key" + "material").doesNotContain("ciphertext").doesNotContain("plaintext")
						.doesNotContain("secret").doesNotContain("credential").doesNotContain("lastid");
				assertThat(field).as(name + " has no internal id").isNotEqualTo("id");
				assertThat(schema.at("/properties/" + field + "/description").asString()).as(name + "." + field).isNotBlank();
			});
		}
		assertThat(schemas.at("/CryptoStatusResponse/properties").propertyNames()).contains("keyIds", "activeKeyId",
				"columns", "retirableKeyIds", "lastRun");
		assertThat(schemas.at("/RotationRunResponse/properties").propertyNames()).contains("runId", "status", "dryRun",
				"activeKeyId", "batchSize", "cancelRequested", "startedAt", "finishedAt", "columns");
		assertThat(schemas.at("/CryptoStatusResponse/properties/keyIds/examples").toString()
				+ schemas.at("/CryptoStatusResponse/properties/keyIds/example")).contains("k1");
		// only fake, obviously invented values appear anywhere in the schemas
		assertThat(schemas.toString()).doesNotContain("MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
	}

	@Test
	void theAdminGroupExplainsTheRotationProcedureInTheOperationDescription() throws Exception {
		String description = doc("admin").at(pointer(REENCRYPT) + "/post/description").asString();
		assertThat(description).contains("dryRun").contains("409").contains("422");
		assertThat(doc("admin").at(pointer(STATUS) + "/get/description").asString()).contains("retirableKeyIds");
	}
}
