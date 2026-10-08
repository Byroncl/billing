package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.payphone.PayphoneGatewayAdapter;
import com.kodicia.billing.transactions.service.GatewayCapabilitiesSync;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End to end for "a provider with different capabilities is a drop-in": the test-only BANKPAY (bank catalog, EUR,
 * other limits and amount range, partial refunds) next to the real Payphone adapter and the test-only ACMEPAY. The
 * sync, the admin catalog and tenant APIs, the merchant list, the widget {@code features} and the guard all work for
 * it through shared code only; {@link #noMainSourceMentionsTheTestOnlyProvider()} proves nothing in main knows it.
 */
@Import({ BankPayProvider.Config.class, AcmePayProvider.Config.class })
public class SecondProviderCapabilitiesTest extends TransactionsTestSupport {

	static final String PROBE = "/api/v1/merchant/_probe/partial-refund";
	static final String FIXED_DETAIL = "The gateway does not support this operation for this tenant.";

	@Autowired
	GatewayCapabilitiesSync sync;
	@Autowired
	PaymentGatewayRegistry registry;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	com.kodicia.billing.roles.service.RoleAssignmentService roleAssignments;

	private final ObjectMapper json = new ObjectMapper();

	private String bearer() {
		return new AdminTokens(platformUsers, accessTokens, encoder, roleAssignments).bearer();
	}

	private Gateway catalog(String code) {
		return gateways.findAll().stream().filter(g -> g.getCode().equals(code)).findFirst()
				.orElseGet(() -> gateways.saveAndFlush(Gateway.create(code, code, null)));
	}

	private void seedAndSync() {
		catalog(PayphoneGatewayAdapter.CODE);
		catalog(AcmePayProvider.CODE);
		catalog(BankPayProvider.CODE);
		sync.sync();
	}

	private Tenant tenant() {
		return merchant(ApiKeyScope.GATEWAYS_READ, ApiKeyScope.TRANSACTIONS_READ).tenant();
	}

	/** A merchant (both scopes) whose ONLY enabled gateway of interest is {@code code}, with optional restrictions. */
	private Merchant merchantOn(String code, Capability... disabled) {
		Merchant base = merchant(ApiKeyScope.GATEWAYS_READ, ApiKeyScope.TRANSACTIONS_READ);
		Gateway g = catalog(code);
		TenantGateway tg = TenantGateway.create(base.tenant().getId(), g,
				cipher.encrypt("{\"merchantCode\":\"M-SECRET\",\"token\":\"t\",\"storeId\":\"s\"}"));
		tg.replaceDisabledCapabilities(Set.of(disabled));
		return new Merchant(base.tenant(), base.apiKey(), g, tenantGateways.saveAndFlush(tg), base.key());
	}

	private JsonNode body(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private GatewayCapabilities parse(JsonNode node) {
		@SuppressWarnings("unchecked")
		Map<String, Object> document = json.convertValue(node, Map.class);
		return GatewayCapabilities.fromDocument(document);
	}

	// ---- the sync publishes each provider's own document ----

	@Test
	void eachProvidersOwnDocumentIsMirroredAndServedThroughTheCatalogApi() throws Exception {
		seedAndSync();
		for (String code : List.of(PayphoneGatewayAdapter.CODE, AcmePayProvider.CODE, BankPayProvider.CODE)) {
			Gateway g = catalog(code);
			JsonNode doc = body(mvc.perform(get("/api/v1/gateways/{id}", g.getPublicId()).header("Authorization",
					bearer())).andExpect(status().isOk()).andExpect(jsonPath("$.capabilitiesSyncedAt").isNotEmpty()));
			assertThat(parse(doc.get("capabilities"))).as(code).isEqualTo(registry.find(code).orElseThrow().capabilities());
		}
	}

	@Test
	void bankPayDeclaresWhatPayphoneDoesNot() throws Exception {
		seedAndSync();
		JsonNode bank = body(mvc.perform(get("/api/v1/gateways/{id}", catalog(BankPayProvider.CODE).getPublicId())
				.header("Authorization", bearer())).andExpect(status().isOk())).get("capabilities");
		JsonNode payphone = body(mvc.perform(get("/api/v1/gateways/{id}", catalog("PAYPHONE").getPublicId())
				.header("Authorization", bearer())).andExpect(status().isOk())).get("capabilities");

		assertThat(bank.get("version").asInt()).isEqualTo(1);
		assertThat(bank.at("/supported/BANK_CATALOG").isObject()).isTrue();
		assertThat(bank.at("/supported/LINK_PAYMENT/linksPerMinute").asInt()).isEqualTo(60);
		assertThat(bank.at("/supported/STATUS_QUERY/maxPerMinute").asInt()).isEqualTo(120);
		assertThat(bank.at("/supported/REVERSAL/partial").asBoolean()).isTrue();
		assertThat(bank.get("currencies")).extracting(JsonNode::asString).containsExactly("EUR", "USD");
		assertThat(bank.get("minAmount").decimalValue()).isEqualByComparingTo("1.00");
		assertThat(bank.get("maxAmount").decimalValue()).isEqualByComparingTo("5000.00");

		assertThat(payphone.at("/supported/BANK_CATALOG").isMissingNode()).isTrue();
		// T35a: Payphone reverses the whole amount the same day only; BankPay allows partial amounts with no same-day limit.
		assertThat(payphone.at("/supported/REVERSAL/partial").asBoolean()).isFalse();
		assertThat(payphone.at("/supported/REVERSAL/sameDayOnly").asBoolean()).isTrue();
		assertThat(bank.at("/supported/REVERSAL/sameDayOnly").asBoolean()).isFalse();
		assertThat(payphone.at("/supported/LINK_PAYMENT/ttlHoursMax").asInt()).isEqualTo(24);
		assertThat(payphone.get("currencies")).extracting(JsonNode::asString).containsExactly("USD");
		assertThat(payphone.get("minAmount").decimalValue()).isEqualByComparingTo("0.01");
		assertThat(payphone.get("maxAmount").isNull()).isTrue();
	}

	// ---- tenant restrictions over the admin API ----

	@Test
	void aTenantRestrictsOnlyWhatTheAdapterSupportsAndTheEffectiveSetFollows() throws Exception {
		seedAndSync();
		Tenant tenant = tenant();
		Gateway bank = catalog(BankPayProvider.CODE);
		String base = "/api/v1/tenants/" + tenant.getPublicId() + "/gateways";

		JsonNode created = body(mvc.perform(post(base).header("Authorization", bearer())
				.contentType(MediaType.APPLICATION_JSON).content("{\"gatewayPublicId\":\"" + bank.getPublicId()
						+ "\",\"credentials\":{\"merchantCode\":\"M-1\"},\"disabledCapabilities\":[\"PARTIAL_REFUND\"]}"))
				.andExpect(status().isCreated()));
		assertThat(created.get("disabledCapabilities")).extracting(JsonNode::asString).containsExactly("PARTIAL_REFUND");
		assertThat(created.at("/effectiveCapabilities/supported/PARTIAL_REFUND").isMissingNode()).isTrue();
		assertThat(created.at("/effectiveCapabilities/supported/BANK_CATALOG").isObject()).isTrue();
		String id = created.get("publicId").asString();
		assertThat(created.toString()).doesNotContain("M-1");

		// Restrict more, then everything back; the adapter's document itself never changes.
		JsonNode more = body(mvc.perform(patch(base + "/" + id).header("Authorization", bearer())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"disabledCapabilities\":[\"BANK_CATALOG\",\"STATUS_QUERY\"]}")).andExpect(status().isOk()));
		assertThat(more.at("/effectiveCapabilities/supported").propertyNames()).containsExactlyInAnyOrder("LINK_PAYMENT",
				"PARTIAL_REFUND", "REVERSAL");
		JsonNode cleared = body(mvc.perform(patch(base + "/" + id).header("Authorization", bearer())
				.contentType(MediaType.APPLICATION_JSON).content("{\"disabledCapabilities\":[]}"))
				.andExpect(status().isOk()));
		assertThat(cleared.get("disabledCapabilities")).isEmpty();
		assertThat(parse(cleared.get("effectiveCapabilities"))).isEqualTo(registry.find(BankPayProvider.CODE).orElseThrow()
				.capabilities());

		// Credentials and restrictions can travel together; the restriction survives a credentials-only patch.
		mvc.perform(patch(base + "/" + id).header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"credentials\":{\"merchantCode\":\"M-2\"},\"disabledCapabilities\":[\"REVERSAL\"]}"))
				.andExpect(status().isOk());
		mvc.perform(patch(base + "/" + id).header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"credentials\":{\"merchantCode\":\"M-3\"}}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.disabledCapabilities[0]").value("REVERSAL"));
		mvc.perform(get(base + "/" + id).header("Authorization", bearer())).andExpect(status().isOk())
				.andExpect(jsonPath("$.disabledCapabilities[0]").value("REVERSAL"));
	}

	@Test
	void unknownAndUnsupportedNamesAreRejectedWithFixedDetailsAndNothingIsStored() throws Exception {
		seedAndSync();
		Tenant tenant = tenant();
		String base = "/api/v1/tenants/" + tenant.getPublicId() + "/gateways";
		Gateway bank = catalog(BankPayProvider.CODE);
		Gateway payphone = catalog("PAYPHONE");

		mvc.perform(post(base).header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"gatewayPublicId\":\"" + bank.getPublicId()
						+ "\",\"credentials\":{\"merchantCode\":\"M-1\"},\"disabledCapabilities\":[\"NOPE_xyz\"]}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(containsString("known")))
				.andExpect(content().string(org.hamcrest.Matchers.not(containsString("NOPE_xyz"))));
		// BANK_CATALOG exists in the vocabulary but PAYPHONE does not support it (REVERSAL is supported since T35a).
		mvc.perform(post(base).header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"gatewayPublicId\":\"" + payphone.getPublicId()
						+ "\",\"credentials\":{\"token\":\"t\",\"storeId\":\"s\"},\"disabledCapabilities\":[\"BANK_CATALOG\"]}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value(containsString("capabilities the gateway supports")));

		assertThat(tenantGateways.existsByTenantIdAndGatewayId(tenant.getId(), bank.getId())).isFalse();
		assertThat(tenantGateways.existsByTenantIdAndGatewayId(tenant.getId(), payphone.getId())).isFalse();
	}

	// ---- merchant endpoint: the effective set, same shape as the catalog ----

	@Test
	void theMerchantSeesTheEffectiveSetInTheCatalogShapeAndNoCredentials() throws Exception {
		seedAndSync();
		Merchant m = merchantOn(BankPayProvider.CODE, Capability.BANK_CATALOG);
		TenantGateway payphone = tenantGateways.saveAndFlush(TenantGateway.create(m.tenant().getId(),
				catalog("PAYPHONE"), cipher.encrypt("{\"token\":\"p-secret\",\"storeId\":\"s-secret\"}")));
		assertThat(payphone.isEnabled()).isTrue();

		ResultActions list = mvc.perform(get("/api/v1/merchant/gateways").header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk());
		String raw = list.andReturn().getResponse().getContentAsString();
		JsonNode gatewaysNode = json.readTree(raw).get("gateways");

		JsonNode bank = null;
		JsonNode pay = null;
		for (JsonNode node : gatewaysNode) {
			if (node.get("code").asString().equals(BankPayProvider.CODE)) {
				bank = node;
			}
			else if (node.get("code").asString().equals("PAYPHONE")) {
				pay = node;
			}
		}
		assertThat(gatewaysNode.size()).as("the key's tenant has these two (plus the seeded random one)").isEqualTo(3);
		assertThat(bank).isNotNull();
		assertThat(pay).isNotNull();
		assertThat(bank.at("/effectiveCapabilities/supported/BANK_CATALOG").isMissingNode()).isTrue();
		assertThat(bank.at("/effectiveCapabilities/supported/LINK_PAYMENT").isObject()).isTrue();
		assertThat(parse(pay.get("effectiveCapabilities"))).isEqualTo(registry.find("PAYPHONE").orElseThrow()
				.capabilities());
		assertThat(raw).doesNotContain("M-SECRET").doesNotContain("p-secret").doesNotContain("s-secret")
				.doesNotContain("merchantCode").doesNotContain("storeId").doesNotContain("publicId");
	}

	@Test
	void anotherTenantNeverSeesYourGateways() throws Exception {
		seedAndSync();
		Merchant mine = merchantOn(BankPayProvider.CODE);
		Merchant other = merchant(ApiKeyScope.GATEWAYS_READ);

		String body = mvc.perform(get("/api/v1/merchant/gateways").header(KEY_HEADER, other.apiKey()))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat(body).doesNotContain(BankPayProvider.CODE).contains(other.code());
		assertThat(mine.code()).isEqualTo(BankPayProvider.CODE);
	}

	// ---- widget features ----

	private JsonNode features(Merchant m) throws Exception {
		Seeded s = seedOpenSession(m, "15.00");
		return body(mvc.perform(get("/api/v1/checkout/session").headers(widgetHeaders(s.token())))
				.andExpect(status().isOk())).get("features");
	}

	@Test
	void bankSelectionIsOfferedOnlyWhereTheEffectiveSetHasABankCatalog() throws Exception {
		seedAndSync();

		JsonNode bank = features(merchantOn(BankPayProvider.CODE));
		assertThat(bank.get("bankSelection").asBoolean()).isTrue();
		assertThat(bank.get("linkPayment").asBoolean()).isTrue();
		assertThat(bank.get("directCharge").asBoolean()).isFalse();
		assertThat(bank.propertyNames()).containsExactlyInAnyOrder("bankSelection", "linkPayment", "directCharge");

		for (String code : List.of("PAYPHONE", AcmePayProvider.CODE)) {
			JsonNode other = features(merchantOn(code));
			assertThat(other.get("bankSelection").asBoolean()).as(code).isFalse();
			assertThat(other.get("linkPayment").asBoolean()).as(code).isTrue();
			assertThat(other.get("directCharge").asBoolean()).as(code).isFalse();
		}

		// The tenant switches the catalog off: the widget no longer offers it.
		JsonNode restricted = features(merchantOn(BankPayProvider.CODE, Capability.BANK_CATALOG));
		assertThat(restricted.get("bankSelection").asBoolean()).isFalse();
		assertThat(restricted.get("linkPayment").asBoolean()).isTrue();
	}

	@Test
	void theWidgetViewStillHasNoTenantDataAndOnlyBooleansInFeatures() throws Exception {
		seedAndSync();
		Merchant m = merchantOn(BankPayProvider.CODE);
		Seeded s = seedOpenSession(m, "15.00");

		String raw = mvc.perform(get("/api/v1/checkout/session").headers(widgetHeaders(s.token())))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		JsonNode features = json.readTree(raw).get("features");
		features.propertyNames().forEach(name -> assertThat(features.get(name).isBoolean()).as(name).isTrue());
		assertThat(raw).doesNotContain("1.00").doesNotContain("5000").doesNotContain("linksPerMinute")
				.doesNotContain("EUR").doesNotContain(m.tenant().getSlug()).doesNotContain("M-SECRET");
	}

	// ---- the guard ----

	@Test
	void theGuardAllowsWhatTheAdapterSupportsAndTheTenantKeeps() throws Exception {
		Merchant m = merchantOn(BankPayProvider.CODE);

		mvc.perform(get(PROBE).param("gatewayCode", BankPayProvider.CODE).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));
	}

	@Test
	void theGuardAnswersTheDocumented422WhenTheTenantDisabledTheCapability() throws Exception {
		Merchant m = merchantOn(BankPayProvider.CODE, Capability.PARTIAL_REFUND);

		mvc.perform(get(PROBE).param("gatewayCode", BankPayProvider.CODE).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(422)).andExpect(jsonPath("$.detail").value(FIXED_DETAIL));
	}

	@Test
	void theGuardAnswersTheSame422WhenTheAdapterLacksTheCapability() throws Exception {
		Merchant payphone = merchantOn("PAYPHONE");
		Merchant noAdapter = merchant(ApiKeyScope.TRANSACTIONS_READ);

		mvc.perform(get(PROBE).param("gatewayCode", "PAYPHONE").header(KEY_HEADER, payphone.apiKey()))
				.andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.detail").value(FIXED_DETAIL));
		mvc.perform(get(PROBE).param("gatewayCode", noAdapter.code()).header(KEY_HEADER, noAdapter.apiKey()))
				.andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.detail").value(FIXED_DETAIL));
	}

	// ---- nothing in main knows the test-only provider ----

	@Test
	void noMainSourceMentionsTheTestOnlyProvider() throws IOException {
		try (Stream<Path> files = Files.walk(Path.of("src/main"))) {
			List<String> offenders = files.filter(Files::isRegularFile).filter(p -> {
				try {
					return Files.readString(p).toUpperCase().contains("BANKPAY");
				}
				catch (IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}).map(Path::toString).toList();
			assertThat(offenders).isEmpty();
		}
	}
}
