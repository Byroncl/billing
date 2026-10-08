package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** {@code GET /api/v1/admin/transactions} and {@code /{publicId}} over the real stack with a platform token. */
@Import(AdminTokens.class)
public class AdminTransactionsApiTest extends ViewsTestSupport {

	static final String ADMIN = "/api/v1/admin/transactions";
	static final Instant T0 = Instant.parse("2026-01-10T10:00:00Z");
	static final List<String> ITEM_FIELDS = List.of("publicId", "checkoutSessionPublicId", "tenantPublicId", "tenantName",
			"tenantSlug", "externalId", "amount", "currency", "description", "gatewayCode", "status", "gatewayReference",
			"hasPaymentLink", "createdAt", "updatedAt", "refundedAmount");

	@Autowired
	AdminTokens admin;

	private final ObjectMapper json = new ObjectMapper();

	/**
	 * <pre>
	 * Alpha Co (gateway gA1, second gateway gA2): a1 ext-1 APPROVED 10.00 (link, 3 events), a2 ext-2 PENDING 20.00,
	 *                                           a3 ext-1 CANCELED 5.00 on gA2
	 * Beta Co (gateway gB): b1 AWAITING_PAYMENT 30.00 (link), b2 EXPIRED 1.00, b3 DECLINED 2.00, b4 QUEUED 3.00, b5 FAILED 4.00
	 * created at T0, +1 min, ... +7 min in the order above: every one of the 8 statuses appears exactly once.
	 * </pre>
	 */
	record Data(Merchant alpha, Merchant beta, Gateway gA2, TenantGateway tgA2, Transaction a1, Transaction a2,
			Transaction a3, Transaction b1, Transaction b2, Transaction b3, Transaction b4, Transaction b5) {
	}

	Data seed() {
		Merchant alpha = namedMerchant("Alpha Co");
		Merchant beta = namedMerchant("Beta Co");
		Gateway gA2 = newGateway();
		TenantGateway tgA2 = enable(alpha.tenant(), gA2);
		Transaction a1 = seedLinked(alpha, "ext-1", "10.00", T0);
		a1.transitionTo(EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.WORKER, "3", "ref-A1", T0.plusSeconds(20));
		transactions.saveAndFlush(a1);
		TimelineSeeds.approvedViaLink(events, a1, T0);
		Transaction a2 = seedTransaction(alpha, "ext-2", "20.00", TransactionStatus.PENDING, T0.plusSeconds(60));
		Transaction a3 = seedTransaction(alpha.tenant(), tgA2, "ext-1", "5.00", TransactionStatus.CANCELED, T0.plusSeconds(120));
		Transaction b1 = seedLinked(beta, "b-1", "30.00", T0.plusSeconds(180));
		Transaction b2 = seedTransaction(beta, "b-2", "1.00", TransactionStatus.EXPIRED, T0.plusSeconds(240));
		Transaction b3 = seedTransaction(beta, "b-3", "2.00", TransactionStatus.DECLINED, T0.plusSeconds(300));
		Transaction b4 = seedTransaction(beta, "b-4", "3.00", TransactionStatus.QUEUED, T0.plusSeconds(360));
		Transaction b5 = seedTransaction(beta, "b-5", "4.00", TransactionStatus.FAILED, T0.plusSeconds(420));
		return new Data(alpha, beta, gA2, tgA2, a1, a2, a3, b1, b2, b3, b4, b5);
	}

	private ResultActions call(String query) throws Exception {
		return mvc.perform(get(ADMIN + query).header("Authorization", admin.bearer()));
	}

	private String body(String query) throws Exception {
		return call(query).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	private List<String> externalIds(String query) throws Exception {
		List<String> ids = new ArrayList<>();
		json.readTree(body(query)).get("content").forEach(i -> ids.add(i.get("externalId").asString()));
		return ids;
	}

	private List<Double> amounts(String query) throws Exception {
		List<Double> amounts = new ArrayList<>();
		json.readTree(body(query)).get("content").forEach(i -> amounts.add(i.get("amount").decimalValue().doubleValue()));
		return amounts;
	}

	private void assertProblem(ResultActions r, int status) throws Exception {
		r.andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(status));
	}

	private static String pid(Merchant m) {
		return m.tenant().getPublicId().toString();
	}

	// ---------------- content ----------------

	@Test
	void itemsCarryTheTenantAndTheTransactionFieldsOnly() throws Exception {
		Data d = seed();
		JsonNode content = json.readTree(body("?tenantPublicId=" + pid(d.alpha()))).get("content");
		assertThat(content.size()).isEqualTo(3);
		JsonNode first = content.get(2); // oldest last (createdAt desc): a1
		List<String> names = new ArrayList<>();
		first.propertyNames().forEach(names::add);
		assertThat(names).containsExactlyInAnyOrderElementsOf(ITEM_FIELDS);
		assertThat(first.get("publicId").asString()).isEqualTo(d.a1().getPublicId().toString());
		assertThat(first.get("tenantPublicId").asString()).isEqualTo(pid(d.alpha()));
		assertThat(first.get("tenantName").asString()).isEqualTo("Alpha Co");
		assertThat(first.get("tenantSlug").asString()).isEqualTo(d.alpha().tenant().getSlug());
		assertThat(first.get("externalId").asString()).isEqualTo("ext-1");
		assertThat(first.get("amount").decimalValue()).isEqualByComparingTo("10.00");
		assertThat(first.get("currency").asString()).isEqualTo("USD");
		assertThat(first.get("description").asString()).isEqualTo("desc");
		assertThat(first.get("gatewayCode").asString()).isEqualTo(d.alpha().code());
		assertThat(first.get("status").asString()).isEqualTo("APPROVED");
		assertThat(first.get("gatewayReference").asString()).isEqualTo("ref-A1");
		assertThat(first.get("checkoutSessionPublicId").asString()).isNotBlank();
		assertThat(first.get("createdAt").asString()).isEqualTo(T0.toString());
		assertThat(first.get("updatedAt").asString()).isNotBlank();
		// A pending transaction has no gateway reference: null is serialized explicitly.
		JsonNode pending = content.get(1);
		assertThat(pending.get("status").asString()).isEqualTo("PENDING");
		assertThat(pending.has("gatewayReference")).isTrue();
		assertThat(pending.get("gatewayReference").isNull()).isTrue();
	}

	@Test
	void theResponsesNeverLeakTheLinkTheClientReferenceMetadataOrInternalIds() throws Exception {
		Data d = seed();
		String list = body("");
		String detailBody = body("/" + d.a1().getPublicId());
		for (String raw : List.of(list, detailBody)) {
			assertThat(raw).doesNotContain("paymentUrl").doesNotContain("payment_url").doesNotContain("PaymentUrl")
					.doesNotContain("http").doesNotContain(LINK_URL).doesNotContain("secret-link")
					.doesNotContain(CLIENT_REF).doesNotContain("clientRef").doesNotContain("client_ref")
					.doesNotContain("gatewayClientRef").doesNotContain("metadata").doesNotContain(SECRET_METADATA)
					.doesNotContain("paymentExpiresAt").doesNotContain("\"id\"").doesNotContain("\"tenantId\"")
					.doesNotContain("credentials");
		}
		JsonNode root = json.readTree(list);
		root.get("content").forEach(i -> {
			assertThat(i.has("id")).isFalse();
			assertThat(i.has("tenantId")).isFalse();
			assertThat(i.has("tenantGatewayId")).isFalse();
			assertThat(i.has("checkoutSessionId")).isFalse();
		});
	}

	@Test
	void hasPaymentLinkIsTrueOnlyWhenALinkExists() throws Exception {
		Data d = seed();
		JsonNode all = json.readTree(body("?size=100")).get("content");
		int withLink = 0;
		for (JsonNode item : all) {
			String publicId = item.get("publicId").asString();
			boolean expected = publicId.equals(d.a1().getPublicId().toString())
					|| publicId.equals(d.b1().getPublicId().toString());
			assertThat(item.get("hasPaymentLink").asBoolean()).as(item.get("publicId").asString()).isEqualTo(expected);
			if (expected) {
				withLink++;
			}
		}
		assertThat(withLink).isEqualTo(2);
		assertThat(json.readTree(body("/" + d.a1().getPublicId())).get("hasPaymentLink").asBoolean()).isTrue();
		assertThat(json.readTree(body("/" + d.a2().getPublicId())).get("hasPaymentLink").asBoolean()).isFalse();
	}

	// ---------------- filters ----------------

	@Test
	void listsEveryTenantNewestFirstWithPaginationMetadata() throws Exception {
		seed();
		call("").andExpect(status().isOk()).andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(20))
				.andExpect(jsonPath("$.totalElements").value(8)).andExpect(jsonPath("$.totalPages").value(1))
				.andExpect(jsonPath("$.content.length()").value(8))
				.andExpect(jsonPath("$.content[0].externalId").value("b-5"))
				.andExpect(jsonPath("$.content[7].externalId").value("ext-1"));
	}

	@Test
	void filtersByTenantPublicId() throws Exception {
		Data d = seed();
		assertThat(externalIds("?tenantPublicId=" + pid(d.alpha()))).containsExactly("ext-1", "ext-2", "ext-1");
		assertThat(externalIds("?tenantPublicId=" + pid(d.beta()))).containsExactly("b-5", "b-4", "b-3", "b-2", "b-1");
		Merchant stranger = namedMerchant("Stranger Co");
		call("?tenantPublicId=" + pid(stranger)).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0))
				.andExpect(jsonPath("$.content.length()").value(0)).andExpect(jsonPath("$.totalPages").value(0));
	}

	@Test
	void filtersByEveryStatus() throws Exception {
		seed();
		for (TransactionStatus s : TransactionStatus.values()) {
			call("?status=" + s).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
					.andExpect(jsonPath("$.content[0].status").value(s.name()));
		}
	}

	@Test
	void filtersByGatewayCodeAndExternalId() throws Exception {
		Data d = seed();
		assertThat(externalIds("?gatewayCode=" + d.alpha().code())).containsExactly("ext-2", "ext-1");
		assertThat(externalIds("?gatewayCode=" + d.gA2().getCode())).containsExactly("ext-1");
		assertThat(externalIds("?gatewayCode=" + d.beta().code())).hasSize(5);
		assertThat(externalIds("?gatewayCode=UNKNOWN")).isEmpty();
		assertThat(externalIds("?externalId=ext-1")).containsExactly("ext-1", "ext-1");
		assertThat(externalIds("?externalId=b-3")).containsExactly("b-3");
		assertThat(externalIds("?externalId=nope")).isEmpty();
	}

	@Test
	void theCreatedRangeIsInclusiveOnBothEnds() throws Exception {
		seed();
		assertThat(externalIds("?createdFrom=" + T0.plusSeconds(60) + "&createdTo=" + T0.plusSeconds(180)))
				.containsExactly("b-1", "ext-1", "ext-2");
		assertThat(externalIds("?createdFrom=" + T0 + "&createdTo=" + T0)).containsExactly("ext-1");
		assertThat(externalIds("?createdTo=" + T0.plusSeconds(59))).containsExactly("ext-1");
		assertThat(externalIds("?createdFrom=" + T0.plusSeconds(421))).isEmpty();
		assertThat(externalIds("?createdFrom=" + T0.plusSeconds(420))).containsExactly("b-5");
	}

	@Test
	void filtersCombineWithAnd() throws Exception {
		Data d = seed();
		assertThat(externalIds("?tenantPublicId=" + pid(d.alpha()) + "&externalId=ext-1&status=CANCELED"))
				.containsExactly("ext-1");
		assertThat(externalIds("?tenantPublicId=" + pid(d.alpha()) + "&externalId=ext-1&status=PENDING")).isEmpty();
		assertThat(externalIds("?tenantPublicId=" + pid(d.beta()) + "&gatewayCode=" + d.alpha().code())).isEmpty();
		assertThat(externalIds("?gatewayCode=" + d.beta().code() + "&status=EXPIRED&createdFrom=" + T0.plusSeconds(240)
				+ "&createdTo=" + T0.plusSeconds(240))).containsExactly("b-2");
		assertThat(externalIds("?tenantPublicId=" + pid(d.beta()) + "&createdFrom=" + T0 + "&createdTo=" + T0.plusSeconds(200)))
				.containsExactly("b-1");
	}

	@Test
	void caseAndBlankHandlingIsTheSameAsTheMerchantList() throws Exception {
		Data d = seed();
		// Blank text filters are ignored, exactly like the merchant list.
		assertThat(externalIds("?externalId=&gatewayCode=")).hasSize(8);
		// Enum and text matching is case sensitive, like the merchant list: a lowercase status is a 400 on both.
		call("?status=approved").andExpect(status().isBadRequest());
		mvc.perform(get(TRANSACTIONS + "?status=approved").header(KEY_HEADER, d.alpha().apiKey()))
				.andExpect(status().isBadRequest());
		assertThat(externalIds("?externalId=EXT-1")).isEmpty();
		assertThat(externalIds("?gatewayCode=" + d.alpha().code().toLowerCase())).isEmpty();
	}

	// ---------------- paging and sort ----------------

	@Test
	void pagesAndSortsOnTheWhitelistedFields() throws Exception {
		Data d = seed();
		String alpha = "tenantPublicId=" + pid(d.alpha());
		assertThat(amounts("?" + alpha + "&sort=createdAt,asc")).containsExactly(10.0, 20.0, 5.0);
		assertThat(amounts("?" + alpha + "&sort=createdAt,desc")).containsExactly(5.0, 20.0, 10.0);
		assertThat(amounts("?" + alpha)).containsExactly(5.0, 20.0, 10.0);
		assertThat(amounts("?" + alpha + "&sort=amount,asc")).containsExactly(5.0, 10.0, 20.0);
		assertThat(amounts("?" + alpha + "&sort=amount,desc")).containsExactly(20.0, 10.0, 5.0);
		call("?size=3&sort=createdAt,asc").andExpect(jsonPath("$.content.length()").value(3))
				.andExpect(jsonPath("$.totalElements").value(8)).andExpect(jsonPath("$.totalPages").value(3))
				.andExpect(jsonPath("$.size").value(3)).andExpect(jsonPath("$.content[0].externalId").value("ext-1"));
		call("?size=3&page=2&sort=createdAt,asc").andExpect(jsonPath("$.content.length()").value(2))
				.andExpect(jsonPath("$.page").value(2)).andExpect(jsonPath("$.content[1].externalId").value("b-5"));
		call("?size=3&page=3").andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(0));
		List<String> byStatus = new ArrayList<>();
		json.readTree(body("?sort=status,asc")).get("content").forEach(i -> byStatus.add(i.get("status").asString()));
		assertThat(byStatus).isSortedAccordingTo(String::compareTo);
		List<String> byStatusDesc = new ArrayList<>();
		json.readTree(body("?sort=status,desc")).get("content").forEach(i -> byStatusDesc.add(i.get("status").asString()));
		assertThat(byStatusDesc).isSortedAccordingTo((x, y) -> y.compareTo(x));
	}

	@Test
	void rowsWithTheSameSortValueKeepAStableOrderAcrossPages() throws Exception {
		Merchant m = namedMerchant("Tie Co");
		for (int i = 0; i < 6; i++) {
			seedTransaction(m, "tie-" + i, "7.00", TransactionStatus.APPROVED, T0);
		}
		List<String> seen = new ArrayList<>();
		for (int page = 0; page < 3; page++) {
			seen.addAll(externalIds("?tenantPublicId=" + pid(m) + "&sort=amount,asc&size=2&page=" + page));
		}
		assertThat(seen).containsExactly("tie-0", "tie-1", "tie-2", "tie-3", "tie-4", "tie-5");
		List<String> desc = new ArrayList<>();
		for (int page = 0; page < 3; page++) {
			desc.addAll(externalIds("?tenantPublicId=" + pid(m) + "&sort=createdAt,desc&size=2&page=" + page));
		}
		// The internal id is always the ascending tie-breaker, whatever the direction of the primary key.
		assertThat(desc).containsExactly("tie-0", "tie-1", "tie-2", "tie-3", "tie-4", "tie-5");
	}

	// ---------------- invalid input ----------------

	@Test
	void invalidInputIsA400ProblemAndAnUnknownTenantIsA404() throws Exception {
		seed();
		for (String bad : List.of("?sort=tenantId", "?sort=id", "?sort=createdAt,sideways", "?sort=createdAt,asc,x",
				"?size=0", "?size=101", "?size=abc", "?page=-1", "?status=BOGUS", "?createdFrom=yesterday",
				"?createdTo=2026-13-45", "?tenantPublicId=not-a-uuid", "?tenantPublicId=123")) {
			assertProblem(call(bad), 400);
		}
		assertProblem(call("?tenantPublicId=" + UUID.randomUUID()), 404);
		// The 404 wins over nothing else: a bad filter next to a valid tenant is still a 400.
		call("?size=100").andExpect(status().isOk());
	}

	// ---------------- detail ----------------

	@Test
	void theDetailIsTheSameItemPlusTheTimeline() throws Exception {
		Data d = seed();
		JsonNode item = json.readTree(body("?tenantPublicId=" + pid(d.alpha()) + "&externalId=ext-1&status=APPROVED"))
				.get("content").get(0);
		JsonNode detail = json.readTree(body("/" + d.a1().getPublicId()));
		List<String> names = new ArrayList<>();
		detail.propertyNames().forEach(names::add);
		List<String> expected = new ArrayList<>(ITEM_FIELDS);
		expected.add("events");
		assertThat(names).containsExactlyInAnyOrderElementsOf(expected);
		for (String field : ITEM_FIELDS) {
			assertThat(detail.get(field)).as(field).isEqualTo(item.get(field));
		}
		assertThat(detail.get("events").size()).isEqualTo(3);
		assertThat(detail.get("events").get(2).get("eventType").asString()).isEqualTo("APPROVED");
		assertThat(detail.get("events").get(2).get("reasonCode").asString()).isEqualTo("PROVIDER_APPROVED");
		assertThat(detail.get("events").get(2).get("source").asString()).isEqualTo("WORKER");
		assertThat(detail.get("events").get(2).get("providerStatus").asString()).isEqualTo("3");
		assertThat(detail.get("events").get(0).get("fromStatus").isNull()).isTrue();
		// A transaction with no events has an empty timeline.
		assertThat(json.readTree(body("/" + d.a2().getPublicId())).get("events").size()).isEqualTo(0);
	}

	@Test
	void theAdminTimelineEqualsTheMerchantTimelineOfTheSameTransaction() throws Exception {
		Data d = seed();
		JsonNode adminEvents = json.readTree(body("/" + d.a1().getPublicId())).get("events");
		JsonNode merchantEvents = json.readTree(mvc.perform(get(TRANSACTIONS + "/" + d.a1().getPublicId() + "/events")
				.header(KEY_HEADER, d.alpha().apiKey())).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString()).get("events");
		assertThat(adminEvents.size()).isEqualTo(3);
		assertThat(adminEvents).isEqualTo(merchantEvents);
	}

	@Test
	void anyTenantsTransactionIsReadableByAdminAndUnknownOrMalformedIdsFail() throws Exception {
		Data d = seed();
		call("/" + d.b1().getPublicId()).andExpect(status().isOk())
				.andExpect(jsonPath("$.tenantName").value("Beta Co")).andExpect(jsonPath("$.hasPaymentLink").value(true));
		assertProblem(call("/" + UUID.randomUUID()), 404);
		assertProblem(call("/not-a-uuid"), 400);
	}

	// ---------------- statement counts ----------------

	private long statements(String path) throws Exception {
		String auth = admin.bearer();
		mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isOk());
		Statistics stats = statistics();
		em.flush();
		em.clear();
		stats.clear();
		mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isOk());
		return stats.getPrepareStatementCount();
	}

	@Test
	void statementCountsDoNotDependOnTheNumberOfTenantsOrTransactions() throws Exception {
		Data d = seed();
		String detail = ADMIN + "/" + d.a1().getPublicId();
		long list2 = statements(ADMIN + "?size=100");
		long listFiltered2 = statements(ADMIN + "?size=100&gatewayCode=" + d.alpha().code() + "&status=APPROVED");
		long detail2 = statements(detail);
		int rows2 = json.readTree(body("?size=100")).get("content").size();
		for (int i = 0; i < 18; i++) {
			Merchant m = namedMerchant("Bulk " + i);
			seedTransaction(m, "bulk-" + i, "1.00", TransactionStatus.APPROVED, T0.plusSeconds(1000 + i));
			seedTransaction(m, "bulk-b" + i, "1.00", TransactionStatus.PENDING, T0.plusSeconds(2000 + i));
		}
		long list20 = statements(ADMIN + "?size=100");
		long listFiltered20 = statements(ADMIN + "?size=100&gatewayCode=" + d.alpha().code() + "&status=APPROVED");
		long detail20 = statements(detail);
		int rows20 = json.readTree(body("?size=100")).get("content").size();
		assertThat(rows2).isEqualTo(8);
		assertThat(rows20).isEqualTo(8 + 36);
		assertThat(list20).as("list statements, 2 vs 20 tenants").isEqualTo(list2);
		assertThat(listFiltered20).as("filtered list statements").isEqualTo(listFiltered2);
		assertThat(detail20).as("detail statements").isEqualTo(detail2);
	}
}
