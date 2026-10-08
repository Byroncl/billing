package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundRefusedException.Refusal;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The merchant refund API (T35a): scopes, tenant isolation, the refund resource (fixed fields, no internal ids), idempotent replay,
 * the refusals (fixed texts), the additive refundedAmount/refundableAmount of the transaction views and the timeline. Runs against
 * the fake Payphone (never the real one) and the test-only BANKPAY provider through the real refund service and job.
 */
public class MerchantRefundApiTest extends RefundTestSupport {

	private final ObjectMapper json = new ObjectMapper();

	private static final List<String> RESOURCE_FIELDS = List.of("publicId", "transactionId", "amount", "currency", "status",
			"reasonCode", "failureCode", "createdAt", "updatedAt");

	/** A Payphone merchant plus a key of the same tenant holding exactly {@code scopes}. */
	private Merchant payphoneWith(ApiKeyScope... scopes) {
		return siblingKey(payphoneMerchant(), scopes);
	}

	private Merchant bankPayWith(ApiKeyScope... scopes) {
		return siblingKey(bankPayMerchant(), scopes);
	}

	private Merchant writer() {
		return payphoneWith(ApiKeyScope.REFUNDS_WRITE, ApiKeyScope.REFUNDS_READ, ApiKeyScope.TRANSACTIONS_READ);
	}

	private MockHttpServletRequestBuilder postRefund(Merchant m, UUID transaction, String body, String idempotencyKey) {
		MockHttpServletRequestBuilder request = post(TRANSACTIONS + "/" + transaction + "/refunds")
				.header(KEY_HEADER, m.apiKey()).contentType(MediaType.APPLICATION_JSON).content(body);
		return idempotencyKey == null ? request : request.header("Idempotency-Key", idempotencyKey);
	}

	private ResultActions refund(Merchant m, UUID transaction, String body) throws Exception {
		return mvc.perform(postRefund(m, transaction, body, null));
	}

	private ResultActions listRefunds(Merchant m, UUID transaction) throws Exception {
		return mvc.perform(get(TRANSACTIONS + "/" + transaction + "/refunds").header(KEY_HEADER, m.apiKey()));
	}

	private ResultActions getRefund(Merchant m, String publicId) throws Exception {
		return mvc.perform(get("/api/v1/merchant/refunds/" + publicId).header(KEY_HEADER, m.apiKey()));
	}

	private JsonNode body(ResultActions actions) throws Exception {
		return json.readTree(actions.andReturn().getResponse().getContentAsString());
	}

	private static String full() {
		return "{\"reasonCode\":\"CUSTOMER_REQUEST\"}";
	}

	// ---------------- creating ----------------

	@Test
	void aFullRefundIsAcceptedWith202AndTheFixedResourceThenCompletedByTheJob() throws Exception {
		Merchant m = writer();
		Transaction t = approved(m, "25.00");

		MvcResult created = refund(m, t.getPublicId(), full()).andExpect(status().isAccepted())
				.andExpect(jsonPath("$.status").value("REQUESTED")).andExpect(jsonPath("$.amount").value(25.0))
				.andExpect(jsonPath("$.currency").value("USD")).andExpect(jsonPath("$.reasonCode").value("CUSTOMER_REQUEST"))
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.failureCode").value((Object) null)).andReturn();
		JsonNode resource = json.readTree(created.getResponse().getContentAsString());
		assertThat(fieldNames(resource)).containsExactlyInAnyOrderElementsOf(RESOURCE_FIELDS);

		drain();

		getRefund(m, resource.get("publicId").asString()).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.failureCode").value((Object) null));
		assertThat(statusOf(t)).isEqualTo("APPROVED");
	}

	@Test
	void aPartialRefundOnAProviderThatCannotDoPartialsIs409WithTheFixedText() throws Exception {
		Merchant m = writer();
		Transaction t = approved(m, "25.00");

		refund(m, t.getPublicId(), "{\"amount\":10.00,\"reasonCode\":\"DUPLICATE\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.PARTIAL_NOT_SUPPORTED.message()));
		assertThat(refundRepository.findAll()).isEmpty();
	}

	@Test
	void aPartialRefundOnASecondProviderIsAcceptedAndASecondOneBeyondTheRestIs409() throws Exception {
		Merchant m = bankPayWith(ApiKeyScope.REFUNDS_WRITE, ApiKeyScope.REFUNDS_READ, ApiKeyScope.TRANSACTIONS_READ);
		Transaction t = approved(m, "30.00");

		refund(m, t.getPublicId(), "{\"amount\":10.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isAccepted());
		refund(m, t.getPublicId(), "{\"amount\":25.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.AMOUNT_EXCEEDS_REFUNDABLE.message()));
		refund(m, t.getPublicId(), "{\"amount\":20.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isAccepted());
	}

	@Test
	void aSecondFullRefundAfterTheFirstCompletedIsRefused() throws Exception {
		Merchant m = writer();
		Transaction t = approved(m, "25.00");
		refund(m, t.getPublicId(), full()).andExpect(status().isAccepted());
		drain();

		refund(m, t.getPublicId(), full()).andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.AMOUNT_EXCEEDS_REFUNDABLE.message()));
	}

	@Test
	void aTransactionThatIsNotApprovedIs409() throws Exception {
		Merchant m = writer();
		Transaction t = inStatus(m, "5.00", TransactionStatus.DECLINED);

		refund(m, t.getPublicId(), full()).andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.TRANSACTION_NOT_APPROVED.message()));
	}

	@Test
	void invalidInputIs422Or400() throws Exception {
		Merchant m = bankPayWith(ApiKeyScope.REFUNDS_WRITE, ApiKeyScope.REFUNDS_READ);
		Transaction t = approved(m, "30.00");

		refund(m, t.getPublicId(), "{\"amount\":0,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(m, t.getPublicId(), "{\"amount\":-1,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(m, t.getPublicId(), "{\"amount\":1.234,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(m, t.getPublicId(), "{\"amount\":1.00}").andExpect(status().isBadRequest());
		refund(m, t.getPublicId(), "{\"amount\":1.00,\"reasonCode\":\"BORED\"}").andExpect(status().isBadRequest());
		mvc.perform(postRefund(m, t.getPublicId(), "{\"reasonCode\":\"OTHER\"}", "bad key!"))
				.andExpect(status().isBadRequest());
		assertThat(refundRepository.findAll()).isEmpty();
	}

	// ---------------- idempotency ----------------

	@Test
	void theSameKeyAndBodyReplaysTheSameResourceWithoutASecondRefundOrJob() throws Exception {
		Merchant m = writer();
		Transaction t = approved(m, "25.00");

		JsonNode first = json.readTree(mvc.perform(postRefund(m, t.getPublicId(), full(), "order-77")).andExpect(status().isAccepted())
				.andReturn().getResponse().getContentAsString());
		MvcResult replay = mvc.perform(postRefund(m, t.getPublicId(), full(), "order-77")).andExpect(status().isAccepted())
				.andReturn();

		assertThat(json.readTree(replay.getResponse().getContentAsString())).isEqualTo(first);
		assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
		assertThat(refundRepository.findAll()).hasSize(1);
		assertThat(refundJobs(refundRepository.findAll().get(0))).isEqualTo(1);
	}

	@Test
	void theSameKeyWithAnotherBodyIs422AndTheKeyIsPerApiKey() throws Exception {
		Merchant m = bankPayWith(ApiKeyScope.REFUNDS_WRITE, ApiKeyScope.REFUNDS_READ);
		Merchant sibling = siblingKey(m, ApiKeyScope.REFUNDS_WRITE, ApiKeyScope.REFUNDS_READ);
		Transaction t = approved(m, "30.00");
		mvc.perform(postRefund(m, t.getPublicId(), "{\"amount\":5.00,\"reasonCode\":\"OTHER\"}", "k-1")).andExpect(status().isAccepted());

		mvc.perform(postRefund(m, t.getPublicId(), "{\"amount\":6.00,\"reasonCode\":\"OTHER\"}", "k-1"))
				.andExpect(status().isUnprocessableEntity());
		// Another API key of the same tenant may use the same string for its own, independent refund.
		mvc.perform(postRefund(sibling, t.getPublicId(), "{\"amount\":6.00,\"reasonCode\":\"OTHER\"}", "k-1"))
				.andExpect(status().isAccepted());
		assertThat(refundRepository.findAll()).hasSize(2);
	}

	// ---------------- scopes and tenant isolation ----------------

	@Test
	void writingNeedsRefundsWriteAndReadingNeedsRefundsReadAndNoOldScopeHasEither() throws Exception {
		Merchant onlyRead = payphoneWith(ApiKeyScope.REFUNDS_READ, ApiKeyScope.TRANSACTIONS_READ);
		Merchant onlyWrite = siblingKey(onlyRead, ApiKeyScope.REFUNDS_WRITE);
		ApiKeyScope[] old = java.util.Arrays.stream(ApiKeyScope.values())
				.filter(s -> s != ApiKeyScope.WEBHOOKS_WRITE && s != ApiKeyScope.REFUNDS_WRITE && s != ApiKeyScope.REFUNDS_READ)
				.toArray(ApiKeyScope[]::new);
		assertThat(old).hasSize(8);
		Merchant oldKey = siblingKey(onlyRead, old);
		Transaction t = approved(onlyRead, "25.00");

		refund(onlyRead, t.getPublicId(), full()).andExpect(status().isForbidden());
		refund(oldKey, t.getPublicId(), full()).andExpect(status().isForbidden());
		listRefunds(onlyWrite, t.getPublicId()).andExpect(status().isForbidden());
		listRefunds(oldKey, t.getPublicId()).andExpect(status().isForbidden());
		getRefund(oldKey, UUID.randomUUID().toString()).andExpect(status().isForbidden());
		getRefund(onlyWrite, UUID.randomUUID().toString()).andExpect(status().isForbidden());
		mvc.perform(post(TRANSACTIONS + "/" + t.getPublicId() + "/refunds").contentType(MediaType.APPLICATION_JSON)
				.content(full())).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/merchant/refunds/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
		assertThat(refundRepository.findAll()).isEmpty();
	}

	@Test
	void anotherTenantsTransactionAndRefundAre404EverywhereAndNothingIsWritten() throws Exception {
		Merchant mine = writer();
		Merchant theirs = writer();
		Transaction foreign = approved(theirs, "25.00");
		Refund theirRefund = refunds.create(request(theirs, foreign, null)).refund();

		refund(mine, foreign.getPublicId(), full()).andExpect(status().isNotFound());
		listRefunds(mine, foreign.getPublicId()).andExpect(status().isNotFound());
		getRefund(mine, theirRefund.getPublicId().toString()).andExpect(status().isNotFound());
		getRefund(mine, UUID.randomUUID().toString()).andExpect(status().isNotFound());
		refund(mine, UUID.randomUUID(), full()).andExpect(status().isNotFound());
		assertThat(refundRepository.findAll()).hasSize(1);
	}

	// ---------------- reading ----------------

	@Test
	void theListAnswersTheTransactionsRefundsOldestFirstWithTheFixedFields() throws Exception {
		Merchant m = bankPayWith(ApiKeyScope.REFUNDS_WRITE, ApiKeyScope.REFUNDS_READ);
		Transaction t = approved(m, "30.00");
		refund(m, t.getPublicId(), "{\"amount\":10.00,\"reasonCode\":\"FRAUD\"}").andExpect(status().isAccepted());
		clock.set(START.plusSeconds(5));
		refund(m, t.getPublicId(), "{\"amount\":5.00,\"reasonCode\":\"DUPLICATE\"}").andExpect(status().isAccepted());

		ResultActions list = listRefunds(m, t.getPublicId()).andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].amount").value(10.0))
				.andExpect(jsonPath("$[1].amount").value(5.0)).andExpect(jsonPath("$[0].reasonCode").value("FRAUD"));
		JsonNode items = body(list);
		for (JsonNode item : items) {
			assertThat(fieldNames(item)).containsExactlyInAnyOrderElementsOf(RESOURCE_FIELDS);
		}
	}

	@Test
	void aFailedRefundShowsItsFixedFailureCodeAndNothingElse() throws Exception {
		Merchant m = writer();
		Transaction t = approved(m, "25.00");
		PAYPHONE.reverse = r -> new com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply(400,
				"{\"message\":\"provider secret words\",\"errorCode\":20}");
		JsonNode created = body(refund(m, t.getPublicId(), full()).andExpect(status().isAccepted()));
		drain();

		MvcResult read = getRefund(m, created.get("publicId").asString()).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.failureCode").value("PROVIDER_REJECTED"))
				.andReturn();
		assertThat(read.getResponse().getContentAsString()).doesNotContain("provider secret words").doesNotContain(TOKEN)
				.doesNotContain(STORE);
	}

	@Test
	void noResponseCarriesAnInternalIdATenantIdARequesterOrASecret() throws Exception {
		Merchant m = writer();
		Transaction t = approved(m, "25.00");
		Refund created = refunds.create(request(m, t, null, "k-sentinel")).refund();
		List<String> responses = new ArrayList<>();
		responses.add(refund(siblingKey(m, ApiKeyScope.REFUNDS_WRITE), t.getPublicId(), full()).andReturn().getResponse()
				.getContentAsString());
		responses.add(listRefunds(m, t.getPublicId()).andReturn().getResponse().getContentAsString());
		responses.add(getRefund(m, created.getPublicId().toString()).andReturn().getResponse().getContentAsString());
		responses.add(mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId()).header(KEY_HEADER, m.apiKey())).andReturn()
				.getResponse().getContentAsString());

		for (String response : responses) {
			assertThat(response).doesNotContain("requestedBy").doesNotContain("requested_by").doesNotContain("tenantId")
					.doesNotContain("idempotency").doesNotContain("requestHash").doesNotContain("k-sentinel")
					.doesNotContain(m.apiKey()).doesNotContain(TOKEN).doesNotContain(STORE)
					.doesNotContain("\"id\":").doesNotContain("\"version\"");
		}
		assertThat(capturedLogs()).doesNotContain(m.apiKey()).doesNotContain(TOKEN).doesNotContain("k-sentinel");
	}

	// ---------------- the transaction views ----------------

	@Test
	void theTransactionViewsGainRefundedAndRefundableAmountsAndNothingElseChanges() throws Exception {
		Merchant m = bankPayWith(ApiKeyScope.REFUNDS_WRITE, ApiKeyScope.REFUNDS_READ, ApiKeyScope.TRANSACTIONS_READ);
		Transaction t = approved(m, "30.00");
		Transaction other = approved(m, "12.00");
		String url = TRANSACTIONS + "/" + t.getPublicId();

		mvc.perform(get(url).header(KEY_HEADER, m.apiKey())).andExpect(status().isOk())
				.andExpect(jsonPath("$.refundedAmount").value(0.0)).andExpect(jsonPath("$.refundableAmount").value(30.0))
				.andExpect(jsonPath("$.amount").value(30.0)).andExpect(jsonPath("$.status").value("APPROVED"));

		refund(m, t.getPublicId(), "{\"amount\":10.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isAccepted());
		// In flight: reserved, so not refundable any more, but not refunded yet.
		mvc.perform(get(url).header(KEY_HEADER, m.apiKey())).andExpect(jsonPath("$.refundedAmount").value(0.0))
				.andExpect(jsonPath("$.refundableAmount").value(20.0));
		drain();
		mvc.perform(get(url).header(KEY_HEADER, m.apiKey())).andExpect(jsonPath("$.refundedAmount").value(10.0))
				.andExpect(jsonPath("$.refundableAmount").value(20.0)).andExpect(jsonPath("$.status").value("APPROVED"));

		MvcResult list = mvc.perform(get(TRANSACTIONS + "?size=50").header(KEY_HEADER, m.apiKey())).andExpect(status().isOk())
				.andReturn();
		for (JsonNode item : json.readTree(list.getResponse().getContentAsString()).get("content")) {
			boolean refunded = item.get("publicId").asString().equals(t.getPublicId().toString());
			assertThat(item.get("refundedAmount").decimalValue()).isEqualByComparingTo(refunded ? "10.00" : "0.00");
			assertThat(item.get("refundableAmount").decimalValue()).isEqualByComparingTo(refunded ? "20.00"
					: other.getPublicId().toString().equals(item.get("publicId").asString()) ? "12.00" : "0.00");
		}
	}

	@Test
	void aTransactionThatCannotBeRefundedShowsZeroRefundable() throws Exception {
		Merchant m = writer();
		Transaction t = inStatus(m, "5.00", TransactionStatus.DECLINED);

		mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId()).header(KEY_HEADER, m.apiKey()))
				.andExpect(jsonPath("$.refundedAmount").value(0.0)).andExpect(jsonPath("$.refundableAmount").value(0.0));
	}

	@Test
	void theTimelineShowsTheRefundEventsWithFixedCodes() throws Exception {
		Merchant m = writer();
		Transaction t = approved(m, "25.00");
		refund(m, t.getPublicId(), full()).andExpect(status().isAccepted());
		drain();

		JsonNode events = body(mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId() + "/events").header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk())).get("events");
		List<String> types = new ArrayList<>();
		events.forEach(e -> types.add(e.get("eventType").asString()));
		assertThat(types).contains("REFUND_REQUESTED", "REFUND_COMPLETED");
	}

	@Test
	void theWidgetAndPublicResponsesNeverGainRefundFields() {
		for (Class<?> type : List.of(com.kodicia.billing.transactions.dto.CheckoutResultResponse.class,
				com.kodicia.billing.transactions.dto.PaymentResponse.class,
				com.kodicia.billing.transactions.dto.CheckoutSessionPublicView.class,
				com.kodicia.billing.transactions.dto.CheckoutSessionResponse.class)) {
			for (var component : type.getRecordComponents()) {
				assertThat(component.getName().toLowerCase()).as(type.getSimpleName()).doesNotContain("refund");
			}
		}
	}

	private static List<String> fieldNames(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}
}
