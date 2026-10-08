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

/** The widget document describes the link-based payment `action` and the 502 of the pay operation. */
@SpringBootTest
@AutoConfigureMockMvc
class PayphoneApiDocsTest {

	private static final String PAY = "/paths/~1api~1v1~1checkout~1session~1pay/post";
	private static final String RESULT = "/paths/~1api~1v1~1checkout~1session~1result/get";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode widget() throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/widget")).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString());
	}

	private List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	@Test
	void payResponseSchemaDocumentsTheOptionalAction() throws Exception {
		JsonNode doc = widget();
		JsonNode props = doc.at("/components/schemas/PaymentResponse/properties");
		assertThat(names(props)).containsExactlyInAnyOrder("transactionPublicId", "status", "action", "phase", "queue");
		assertThat(props.at("/action/description").asString()).contains("OPEN_URL");
		assertThat(doc.at("/components/schemas/PaymentResponse/required").toString()).doesNotContain("action");
	}

	@Test
	void actionSchemaHasTypeUrlAndExpiresAt() throws Exception {
		JsonNode doc = widget();
		JsonNode props = doc.at("/components/schemas/PaymentAction/properties");
		assertThat(names(props)).containsExactlyInAnyOrder("type", "url", "expiresAt");
		assertThat(props.at("/type/allowableValues").toString() + props.at("/type/enum").toString())
				.contains("OPEN_URL");
	}

	@Test
	void resultSchemaDocumentsTheActionAndTheOperationExplainsIt() throws Exception {
		JsonNode doc = widget();
		assertThat(names(doc.at("/components/schemas/CheckoutResultResponse/properties")))
				.containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action", "phase", "queue");
		String description = doc.at(RESULT + "/description").asString();
		assertThat(description).contains("action").contains("OPEN_URL").containsIgnoringCase("new window");
		assertThat(description).containsIgnoringCase("iframe");
	}

	@Test
	void payDocuments502WithRetryAfter() throws Exception {
		JsonNode response = widget().at(PAY + "/responses/502");
		assertThat(response.isMissingNode()).isFalse();
		assertThat(response.at("/description").asString()).contains("payment link");
		assertThat(response.at("/headers/Retry-After").isMissingNode()).isFalse();
		assertThat(response.at("/content/application~1problem+json/schema/$ref").asString()).endsWith("ProblemDetail");
	}

	@Test
	void payDescriptionExplainsTheLinkFlow() throws Exception {
		String description = widget().at(PAY + "/description").asString();
		assertThat(description).contains("action").contains("OPEN_URL");
	}

	@Test
	void other502sAreNotInventedOnTheOtherWidgetOperations() throws Exception {
		JsonNode doc = widget();
		assertThat(doc.at(RESULT + "/responses/502").isMissingNode()).isTrue();
		assertThat(doc.at("/paths/~1api~1v1~1checkout~1session/get/responses/502").isMissingNode()).isTrue();
	}
}
