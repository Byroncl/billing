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

/** The four tenant report endpoints are documented in the merchant group only. */
@SpringBootTest
@AutoConfigureMockMvc
class ReportsApiDocsTest {

	static final List<String> REPORT_PATHS = List.of("/api/v1/merchant/reports/summary",
			"/api/v1/merchant/reports/timeseries", "/api/v1/merchant/reports/by-gateway",
			"/api/v1/merchant/reports/limits-usage");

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
	void reportsLiveInTheMerchantGroupOnly() throws Exception {
		List<String> merchant = new ArrayList<>();
		doc("merchant").get("paths").propertyNames().forEach(merchant::add);
		assertThat(merchant).containsAll(REPORT_PATHS);
		assertThat(doc("widget").get("paths").toString()).doesNotContain("/reports/");
		// The admin group documents the cross-tenant reports (see AdminReportsApiDocsTest), never the merchant ones.
		assertThat(doc("admin").get("paths").toString()).doesNotContain("/merchant/reports/");
	}

	@Test
	void everyReportIsTaggedSummarizedAndSecuredByApiKey() throws Exception {
		JsonNode merchant = doc("merchant");
		for (String path : REPORT_PATHS) {
			JsonNode op = merchant.at(pointer(path) + "/get");
			assertThat(op.isMissingNode()).as(path).isFalse();
			assertThat(op.at("/tags/0").asString()).as(path).isEqualTo("Reports");
			assertThat(op.get("summary").asString()).as(path).isNotBlank();
			assertThat(op.get("description").asString()).as(path).isNotBlank();
			assertThat(op.at("/security/0/ApiKeyAuth").isMissingNode()).as(path).isFalse();
			assertThat(op.at("/responses/200").isMissingNode()).as(path).isFalse();
			assertThat(op.at("/responses/401").isMissingNode()).as(path).isFalse();
			assertThat(op.at("/responses/403").isMissingNode()).as(path).isFalse();
		}
	}

	@Test
	void rangeAndGranularityParametersAreDescribed() throws Exception {
		JsonNode merchant = doc("merchant");
		for (String path : REPORT_PATHS.subList(0, 3)) {
			JsonNode params = merchant.at(pointer(path) + "/get/parameters");
			List<String> names = new ArrayList<>();
			params.forEach(p -> {
				names.add(p.get("name").asString());
				assertThat(p.get("description").asString()).as(path + " " + p.get("name")).isNotBlank();
			});
			assertThat(names).contains("from", "to");
			assertThat(merchant.at(pointer(path) + "/get/responses/400").isMissingNode()).as(path).isFalse();
		}
		assertThat(merchant.at(pointer(REPORT_PATHS.get(1)) + "/get/parameters").toString()).contains("granularity");
		assertThat(merchant.at(pointer(REPORT_PATHS.get(3)) + "/get/parameters").isMissingNode()
				|| merchant.at(pointer(REPORT_PATHS.get(3)) + "/get/parameters").isEmpty()).isTrue();
	}

	@Test
	void responseSchemasDocumentTheFigures() throws Exception {
		JsonNode schemas = doc("merchant").at("/components/schemas");
		for (String name : List.of("SummaryResponse", "TimeseriesResponse", "ByGatewayResponse",
				"LimitsUsageResponse")) {
			assertThat(schemas.at("/" + name).isMissingNode()).as(name).isFalse();
		}
		assertThat(schemas.at("/SummaryResponse/properties/approvalRate/description").asString())
				.containsIgnoringCase("null");
		assertThat(schemas.at("/SummaryResponse/properties/averageApprovedTicket/description").asString())
				.isNotBlank();
	}
}
