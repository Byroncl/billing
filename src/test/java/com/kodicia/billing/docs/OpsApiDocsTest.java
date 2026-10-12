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

/** The support-tool endpoints (outbox operations and the staff audit trail) are documented in the admin group only. */
@SpringBootTest
@AutoConfigureMockMvc
class OpsApiDocsTest {

	static final String OUTBOX = "/api/v1/admin/ops/outbox";
	static final String AUDIT = "/api/v1/admin/ops/audit";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString());
	}

	private static String pointer(String path, String method) {
		return "/paths/" + path.replace("/", "~1") + "/" + method;
	}

	private static List<String> paramNames(JsonNode op) {
		List<String> names = new ArrayList<>();
		op.path("parameters").forEach(p -> names.add(p.get("name").asString()));
		return names;
	}

	private record Endpoint(String path, String method, String tag) {
	}

	private static final List<Endpoint> ENDPOINTS = List.of(new Endpoint(OUTBOX + "/summary", "get", "Admin ops: outbox"),
			new Endpoint(OUTBOX + "/jobs", "get", "Admin ops: outbox"),
			new Endpoint(OUTBOX + "/jobs/{publicId}", "get", "Admin ops: outbox"),
			new Endpoint(OUTBOX + "/jobs/{publicId}/retry", "post", "Admin ops: outbox"),
			new Endpoint(OUTBOX + "/jobs/{publicId}/cancel", "post", "Admin ops: outbox"),
			new Endpoint(AUDIT, "get", "Admin ops: audit"));

	@Test
	void theOpsEndpointsLiveInTheAdminGroupOnly() throws Exception {
		List<String> admin = new ArrayList<>();
		doc("admin").get("paths").propertyNames().forEach(admin::add);
		assertThat(admin).containsAll(ENDPOINTS.stream().map(Endpoint::path).toList());
		for (String other : List.of("merchant", "widget", "auth")) {
			assertThat(doc(other).get("paths").toString()).doesNotContain("/api/v1/admin");
		}
	}

	@Test
	void everyEndpointIsTaggedSummarizedSecuredByTheBearerTokenAndListsItsErrors() throws Exception {
		JsonNode admin = doc("admin");
		for (Endpoint e : ENDPOINTS) {
			JsonNode op = admin.at(pointer(e.path(), e.method()));
			assertThat(op.isMissingNode()).as(e.path()).isFalse();
			assertThat(op.at("/tags/0").asString()).as(e.path()).isEqualTo(e.tag());
			assertThat(op.get("summary").asString()).as(e.path()).isNotBlank();
			assertThat(op.get("description").asString()).as(e.path()).isNotBlank();
			assertThat(op.at("/security/0/BearerAuth").isMissingNode()).as(e.path()).isFalse();
			assertThat(op.at("/security/0/ApiKeyAuth").isMissingNode()).as(e.path()).isTrue();
			for (String code : List.of("200", "401", "403", "429", "503")) {
				assertThat(op.at("/responses/" + code).isMissingNode()).as(e.path() + " " + code).isFalse();
			}
			op.path("parameters").forEach(p -> assertThat(p.path("description").asString()).as(e.path() + " " + p.get("name"))
					.isNotBlank());
		}
		for (Endpoint e : ENDPOINTS.subList(2, 5)) {
			assertThat(admin.at(pointer(e.path(), e.method()) + "/responses/404").isMissingNode()).as(e.path()).isFalse();
			assertThat(admin.at(pointer(e.path(), e.method()) + "/responses/400").isMissingNode()).as(e.path()).isFalse();
		}
		for (Endpoint e : ENDPOINTS.subList(3, 5)) {
			assertThat(admin.at(pointer(e.path(), e.method()) + "/responses/409").isMissingNode()).as(e.path()).isFalse();
		}
		assertThat(admin.at(pointer(AUDIT, "get") + "/responses/404").isMissingNode()).isFalse();
		assertThat(admin.at(pointer(AUDIT, "get") + "/responses/400").isMissingNode()).isFalse();
		assertThat(admin.at(pointer(OUTBOX + "/jobs", "get") + "/responses/400").isMissingNode()).isFalse();
	}

	@Test
	void theParametersAreDocumentedPerEndpoint() throws Exception {
		JsonNode admin = doc("admin");
		assertThat(paramNames(admin.at(pointer(OUTBOX + "/summary", "get")))).isEmpty();
		assertThat(paramNames(admin.at(pointer(OUTBOX + "/jobs", "get")))).containsExactlyInAnyOrder("type", "status",
				"olderThan", "transactionPublicId", "page", "size", "sort");
		assertThat(paramNames(admin.at(pointer(AUDIT, "get")))).containsExactlyInAnyOrder("action", "resultCode", "platformUserPublicId",
				"occurredFrom", "occurredTo", "page", "size", "sort");
		assertThat(paramNames(admin.at(pointer(OUTBOX + "/jobs/{publicId}/retry", "post")))).containsExactly("publicId");
	}

	@Test
	void theActionsExplainTheirRulesTheirConflictsAndTheAuditRow() throws Exception {
		JsonNode admin = doc("admin");
		String retry = admin.at(pointer(OUTBOX + "/jobs/{publicId}/retry", "post") + "/description").asString();
		assertThat(retry).contains("DEAD").contains("PENDING").contains("409").contains("final").contains("audit");
		String cancel = admin.at(pointer(OUTBOX + "/jobs/{publicId}/cancel", "post") + "/description").asString();
		assertThat(cancel).contains("DEAD").contains("PENDING").contains("409").contains("SKIPPED").contains("audit");
		String list = admin.at(pointer(OUTBOX + "/jobs", "get") + "/description").asString();
		assertThat(list).contains("payload").contains("olderThan");
		String audit = admin.at(pointer(AUDIT, "get") + "/description").asString();
		assertThat(audit).contains("OUTBOX_RETRY").contains("append-only");
	}
}
