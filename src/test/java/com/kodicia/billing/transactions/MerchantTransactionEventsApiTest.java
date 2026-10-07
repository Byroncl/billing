package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** {@code GET /api/v1/merchant/transactions/{publicId}/events}: the status timeline of one transaction of the tenant. */
public class MerchantTransactionEventsApiTest extends ViewsTestSupport {

	static final Instant T0 = Instant.parse("2026-01-10T10:00:00Z");
	static final List<String> EVENT_FIELDS = List.of("fromStatus", "toStatus", "eventType", "reasonCode", "source",
			"providerStatus", "occurredAt");

	private final ObjectMapper json = new ObjectMapper();

	private Merchant reader() {
		return merchant(ApiKeyScope.TRANSACTIONS_READ);
	}

	private ResultActions timeline(Merchant m, Object publicId) throws Exception {
		return mvc.perform(get(TRANSACTIONS + "/" + publicId + "/events").header(KEY_HEADER, m.apiKey()));
	}

	private String body(Merchant m, Transaction t) throws Exception {
		return timeline(m, t.getPublicId()).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	@Test
	void aLinkPaymentShowsExactlyItsThreeEventsWithReasonAndSource() throws Exception {
		Merchant m = reader();
		Transaction t = seedTransaction(m, "order-1", "12.00", TransactionStatus.APPROVED, T0);
		TimelineSeeds.approvedViaLink(events, t, T0);
		timeline(m, t.getPublicId()).andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.events.length()").value(3))
				.andExpect(jsonPath("$.events[0].fromStatus").value((Object) null))
				.andExpect(jsonPath("$.events[0].toStatus").value("PENDING"))
				.andExpect(jsonPath("$.events[0].eventType").value("CREATED"))
				.andExpect(jsonPath("$.events[0].reasonCode").value((Object) null))
				.andExpect(jsonPath("$.events[0].source").value("WIDGET"))
				.andExpect(jsonPath("$.events[0].providerStatus").value((Object) null))
				.andExpect(jsonPath("$.events[0].occurredAt").value(T0.toString()))
				.andExpect(jsonPath("$.events[1].fromStatus").value("PENDING"))
				.andExpect(jsonPath("$.events[1].toStatus").value("AWAITING_PAYMENT"))
				.andExpect(jsonPath("$.events[1].eventType").value("LINK_CREATED"))
				.andExpect(jsonPath("$.events[1].reasonCode").value((Object) null))
				.andExpect(jsonPath("$.events[1].source").value("WIDGET"))
				.andExpect(jsonPath("$.events[2].fromStatus").value("AWAITING_PAYMENT"))
				.andExpect(jsonPath("$.events[2].toStatus").value("APPROVED"))
				.andExpect(jsonPath("$.events[2].eventType").value("APPROVED"))
				.andExpect(jsonPath("$.events[2].reasonCode").value("PROVIDER_APPROVED"))
				.andExpect(jsonPath("$.events[2].source").value("WORKER"))
				.andExpect(jsonPath("$.events[2].providerStatus").value("3"))
				.andExpect(jsonPath("$.events[2].occurredAt").value(T0.plusSeconds(20).toString()));
	}

	@Test
	void nullsAreSerializedExplicitlyAndEachItemHasExactlyTheSevenFields() throws Exception {
		Merchant m = reader();
		Transaction t = seedTransaction(m, "order-1", "12.00", TransactionStatus.PENDING, T0);
		TimelineSeeds.created(events, t, T0);
		JsonNode root = json.readTree(body(m, t));
		List<String> top = new ArrayList<>();
		root.propertyNames().forEach(top::add);
		assertThat(top).containsExactlyInAnyOrder("transactionId", "events");
		JsonNode first = root.get("events").get(0);
		List<String> names = new ArrayList<>();
		first.propertyNames().forEach(names::add);
		assertThat(names).containsExactlyInAnyOrderElementsOf(EVENT_FIELDS);
		assertThat(first.get("fromStatus").isNull()).isTrue();
		assertThat(first.get("reasonCode").isNull()).isTrue();
		assertThat(first.get("providerStatus").isNull()).isTrue();
	}

	@Test
	void eventsAreOrderedByOccurredAtThenByInsertionOrder() throws Exception {
		Merchant m = reader();
		Transaction t = seedTransaction(m, "order-1", "12.00", TransactionStatus.APPROVED, T0);
		// Saved out of chronological order on purpose; the two events at T0+60 tie and keep their insertion order.
		TimelineSeeds.add(events, t, TransactionStatus.AWAITING_PAYMENT, EventType.APPROVED, ReasonCode.PROVIDER_APPROVED,
				Source.WORKER, "3", T0.plusSeconds(120));
		TimelineSeeds.created(events, t, T0);
		TimelineSeeds.add(events, t, TransactionStatus.PENDING, EventType.LINK_QUEUED, null, Source.SYSTEM, null,
				T0.plusSeconds(60));
		TimelineSeeds.add(events, t, TransactionStatus.QUEUED, EventType.LINK_CREATED, null, Source.WORKER, null,
				T0.plusSeconds(60));
		JsonNode list = json.readTree(body(m, t)).get("events");
		List<String> types = new ArrayList<>();
		list.forEach(e -> types.add(e.get("eventType").asString()));
		assertThat(types).containsExactly("CREATED", "LINK_QUEUED", "LINK_CREATED", "APPROVED");
	}

	@Test
	void aTransactionWithoutEventsAnswersAnEmptyTimeline() throws Exception {
		Merchant m = reader();
		Transaction t = seedTransaction(m, "order-1", "12.00", TransactionStatus.PENDING, T0);
		timeline(m, t.getPublicId()).andExpect(status().isOk())
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.events.length()").value(0));
	}

	@Test
	void aTimelineNeverContainsTheEventsOfAnotherTransaction() throws Exception {
		Merchant m = reader();
		Transaction a = seedTransaction(m, "a", "1.00", TransactionStatus.APPROVED, T0);
		Transaction b = seedTransaction(m, "b", "2.00", TransactionStatus.PENDING, T0);
		TimelineSeeds.approvedViaLink(events, a, T0);
		TimelineSeeds.created(events, b, T0);
		assertThat(json.readTree(body(m, a)).get("events").size()).isEqualTo(3);
		assertThat(json.readTree(body(m, b)).get("events").size()).isEqualTo(1);
	}

	@Test
	void anotherTenantsTransactionAndAnUnknownOneAre404() throws Exception {
		Merchant m = reader();
		Merchant other = reader();
		Transaction foreign = seedTransaction(other, "o", "1.00", TransactionStatus.APPROVED, T0);
		TimelineSeeds.approvedViaLink(events, foreign, T0);
		timeline(m, foreign.getPublicId()).andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(404));
		timeline(m, UUID.randomUUID()).andExpect(status().isNotFound());
		// The owner still sees it.
		timeline(other, foreign.getPublicId()).andExpect(status().isOk()).andExpect(jsonPath("$.events.length()").value(3));
	}

	@Test
	void aMalformedIdIsTreatedLikeTheSiblingGetByIdEndpoint() throws Exception {
		Merchant m = reader();
		int sibling = mvc.perform(get(TRANSACTIONS + "/not-a-uuid").header(KEY_HEADER, m.apiKey())).andReturn()
				.getResponse().getStatus();
		int events = timeline(m, "not-a-uuid").andReturn().getResponse().getStatus();
		assertThat(sibling).isEqualTo(400);
		assertThat(events).isEqualTo(sibling);
	}

	@Test
	void theReadScopeAndAKeyAreRequired() throws Exception {
		Merchant createOnly = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		Transaction t = seedTransaction(createOnly, "o", "1.00", TransactionStatus.APPROVED, T0);
		timeline(createOnly, t.getPublicId()).andExpect(status().isForbidden());
		mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId() + "/events")).andExpect(status().isUnauthorized());
		mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId() + "/events").header(KEY_HEADER, "kod_" + "a".repeat(40)))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void theTimelineIsReadOnly() throws Exception {
		Merchant m = reader();
		Transaction t = seedTransaction(m, "a", "1.00", TransactionStatus.APPROVED, T0);
		mvc.perform(post(TRANSACTIONS + "/" + t.getPublicId() + "/events").header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isMethodNotAllowed());
		mvc.perform(delete(TRANSACTIONS + "/" + t.getPublicId() + "/events").header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isMethodNotAllowed());
	}

	@Test
	void theBodyHasNoInternalIdsUrlsReferencesOrMetadata() throws Exception {
		Merchant m = reader();
		Transaction t = seedLinked(m, "order-1", "12.00", T0);
		TimelineSeeds.approvedViaLink(events, t, T0);
		String raw = body(m, t);
		assertThat(raw).doesNotContain("paymentUrl").doesNotContain("payment_url").doesNotContain("http")
				.doesNotContain(LINK_URL).doesNotContain(CLIENT_REF).doesNotContain(SECRET_METADATA).doesNotContain("clientRef")
				.doesNotContain("metadata").doesNotContain("\"id\"").doesNotContain("tenantId")
				.doesNotContain("gatewayReference");
		JsonNode root = json.readTree(raw);
		root.get("events").forEach(e -> assertThat(e.has("id")).isFalse());
		assertThat(root.get("transactionId").asString()).isEqualTo(t.getPublicId().toString());
	}
}
