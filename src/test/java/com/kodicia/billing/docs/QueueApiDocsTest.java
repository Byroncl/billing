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

/** The widget document describes the link queue: the `phase` and `queue` fields and the busy 503 of the pay operation. */
@SpringBootTest
@AutoConfigureMockMvc
class QueueApiDocsTest {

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
	void thePaySchemaDocumentsThePhaseAndTheQueueAsOptional() throws Exception {
		JsonNode doc = widget();
		JsonNode props = doc.at("/components/schemas/PaymentResponse/properties");
		assertThat(names(props)).containsExactlyInAnyOrder("transactionPublicId", "status", "action", "phase", "queue");
		assertThat(props.at("/phase/description").asString()).contains("QUEUED");
		assertThat(props.at("/queue/description").asString()).containsIgnoringCase("position");
		assertThat(doc.at("/components/schemas/PaymentResponse/required").toString()).doesNotContain("phase")
				.doesNotContain("queue");
	}

	@Test
	void theResultSchemaDocumentsThePhaseAndTheQueueAsOptional() throws Exception {
		JsonNode doc = widget();
		JsonNode props = doc.at("/components/schemas/CheckoutResultResponse/properties");
		assertThat(names(props)).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action",
				"phase", "queue");
		assertThat(props.at("/phase/description").asString()).contains("QUEUED").contains("AWAITING_PAYMENT");
		assertThat(doc.at("/components/schemas/CheckoutResultResponse/required").toString()).doesNotContain("phase")
				.doesNotContain("queue");
	}

	@Test
	void theQueueSchemaHasThePositionAndTheEstimate() throws Exception {
		JsonNode doc = widget();
		JsonNode props = doc.at("/components/schemas/QueueInfo/properties");
		assertThat(names(props)).containsExactlyInAnyOrder("position", "estimatedWaitSeconds");
		assertThat(props.at("/position/description").asString()).isNotBlank();
		assertThat(props.at("/estimatedWaitSeconds/description").asString()).isNotBlank();
	}

	@Test
	void thePayOperationExplainsTheQueueAndDocumentsTheBusy503() throws Exception {
		JsonNode doc = widget();
		String description = doc.at(PAY + "/description").asString();
		assertThat(description).contains("QUEUED").containsIgnoringCase("queue").contains("estimatedWaitSeconds");
		JsonNode response = doc.at(PAY + "/responses/503");
		assertThat(response.isMissingNode()).isFalse();
		assertThat(response.at("/description").asString()).contains("temporarily unavailable").contains("busy");
		assertThat(response.at("/headers/Retry-After").isMissingNode()).isFalse();
		assertThat(response.at("/content/application~1problem+json/schema/$ref").asString()).endsWith("ProblemDetail");
	}

	@Test
	void theResultOperationExplainsPhaseAndQueue() throws Exception {
		String description = widget().at(RESULT + "/description").asString();
		assertThat(description).contains("phase").contains("QUEUED").contains("queue").contains("estimatedWaitSeconds");
	}

	@Test
	void thePayOperationExplainsThatAProviderRateLimitQueuesInsteadOfFailing() throws Exception {
		String description = widget().at(PAY + "/description").asString();
		assertThat(description).containsIgnoringCase("rate limit").contains("instead of failing").contains("QUEUED");
	}

	@Test
	void theResultOperationExplainsThatTheOnDemandCheckIsSkippedWhenTheProviderBudgetIsExhausted() throws Exception {
		String description = widget().at(RESULT + "/description").asString();
		assertThat(description).contains("skipped").containsIgnoringCase("budget").containsIgnoringCase("no error");
	}
}
