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

/** The cross-tenant report endpoints are documented in the admin group only, secured by the platform bearer token. */
@SpringBootTest
@AutoConfigureMockMvc
class AdminReportsApiDocsTest {

	static final List<String> PATHS = List.of("/api/v1/admin/reports/summary", "/api/v1/admin/reports/timeseries",
			"/api/v1/admin/reports/by-gateway", "/api/v1/admin/reports/by-tenant", "/api/v1/admin/reports/overview",
			"/api/v1/admin/reports/limits-alerts");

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

	private static List<String> paramNames(JsonNode op) {
		List<String> names = new ArrayList<>();
		op.path("parameters").forEach(p -> names.add(p.get("name").asString()));
		return names;
	}

	@Test
	void adminReportsLiveInTheAdminGroupOnly() throws Exception {
		List<String> admin = new ArrayList<>();
		doc("admin").get("paths").propertyNames().forEach(admin::add);
		assertThat(admin).containsAll(PATHS);
		for (String other : List.of("merchant", "widget", "auth")) {
			assertThat(doc(other).get("paths").toString()).doesNotContain("/api/v1/admin");
		}
	}

	@Test
	void everyReportIsTaggedSummarizedAndSecuredByTheBearerTokenWithErrorResponses() throws Exception {
		JsonNode admin = doc("admin");
		for (String path : PATHS) {
			JsonNode op = admin.at(pointer(path) + "/get");
			assertThat(op.isMissingNode()).as(path).isFalse();
			assertThat(op.at("/tags/0").asString()).as(path).isEqualTo("Admin reports");
			assertThat(op.get("summary").asString()).as(path).isNotBlank();
			assertThat(op.get("description").asString()).as(path).isNotBlank();
			assertThat(op.at("/security/0/BearerAuth").isMissingNode()).as(path).isFalse();
			assertThat(op.at("/security/0/ApiKeyAuth").isMissingNode()).as(path).isTrue();
			assertThat(op.at("/responses/200").isMissingNode()).as(path).isFalse();
			assertThat(op.at("/responses/401").isMissingNode()).as(path).isFalse();
			assertThat(op.at("/responses/403").isMissingNode()).as(path).isFalse();
			// Every admin report takes at least one validated query parameter, except the overview.
			if (!path.endsWith("/overview")) {
				assertThat(op.at("/responses/400").isMissingNode()).as(path).isFalse();
			}
			op.path("parameters").forEach(p -> assertThat(p.path("description").asString())
					.as(path + " " + p.get("name")).isNotBlank());
		}
	}

	@Test
	void parametersAreDocumentedPerEndpoint() throws Exception {
		JsonNode admin = doc("admin");
		for (String path : PATHS.subList(0, 3)) {
			assertThat(paramNames(admin.at(pointer(path) + "/get"))).as(path).contains("from", "to", "tenantPublicId");
			assertThat(admin.at(pointer(path) + "/get/responses/404").isMissingNode()).as(path).isFalse();
		}
		assertThat(paramNames(admin.at(pointer(PATHS.get(1)) + "/get"))).contains("granularity");
		assertThat(paramNames(admin.at(pointer(PATHS.get(3)) + "/get"))).contains("from", "to", "limit")
				.doesNotContain("tenantPublicId");
		assertThat(paramNames(admin.at(pointer(PATHS.get(4)) + "/get"))).isEmpty();
		assertThat(paramNames(admin.at(pointer(PATHS.get(5)) + "/get"))).containsExactlyInAnyOrder("threshold", "limit");
	}

	@Test
	void responseSchemasAreDocumentedWithoutInternalIds() throws Exception {
		JsonNode schemas = doc("admin").at("/components/schemas");
		for (String name : List.of("SummaryResponse", "TimeseriesResponse", "ByGatewayResponse", "ByTenantResponse",
				"PlatformOverviewResponse", "LimitsAlertsResponse")) {
			assertThat(schemas.at("/" + name).isMissingNode()).as(name).isFalse();
			assertThat(schemas.at("/" + name + "/description").asString()).as(name).isNotBlank();
		}
		JsonNode entry = schemas.at("/TenantRanking/properties");
		for (String field : List.of("tenantPublicId", "tenantName", "tenantSlug", "approved", "approvedAmount",
				"approvalRate")) {
			assertThat(entry.has(field)).as(field).isTrue();
		}
		assertThat(entry.has("id")).isFalse();
		assertThat(entry.has("tenantId")).isFalse();
		assertThat(schemas.at("/PlatformOverviewResponse/properties/pendingOlderThanMinutes/description").asString())
				.isNotBlank();
		assertThat(schemas.at("/TenantLimitsAlert/properties/monthlyCount").isMissingNode()).isFalse();
	}
}
