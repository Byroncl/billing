package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The admin side of the notification endpoint with {@code kodicia.public-base-url} set to an https URL: the tenant gateway
 * view shows {@code notificationUrl} for a gateway whose adapter declares the capability, the key is generated or rotated by
 * {@code POST .../notification-key}, and the merchant API never shows either.
 */
@TestPropertySource(properties = "kodicia.public-base-url=https://billing.example.com/")
public class GatewayNotificationConfiguredTest extends GatewayNotificationAdminBase {

	static final String URL_PATTERN = "https://billing\\.example\\.com/api/v1/webhooks/payphone/[A-Za-z0-9_-]{43}/NotificacionPago";
	static final String UNKNOWN_REF = "{\"ClientTransactionId\":\"NOSUCHREF00001\",\"StatusCode\":3}";

	private String answerCodeOf(String key) throws Exception {
		return json(mvc.perform(post("/api/v1/webhooks/payphone/" + key + "/NotificacionPago")
				.contentType(MediaType.APPLICATION_JSON).content(UNKNOWN_REF))).get("ErrorCode").asString();
	}

	@Test
	void rotatingGeneratesTheKeyAndReturnsTheFullUrl() throws Exception {
		Merchant m = payphoneMerchant();

		JsonNode body = json(rotate(m));

		String url = body.get("notificationUrl").asString();
		assertThat(url).matches(URL_PATTERN);
		assertThat(keyOf(url)).isEqualTo(storedKey(m));
		assertThat(body.has("notificationUrlHint")).as("a complete URL needs no hint").isFalse();
		assertThat(body.get("publicId").asString()).isEqualTo(m.tenantGateway().getPublicId().toString());
		assertThat(answerCodeOf(keyOf(url))).as("the generated key reaches the endpoint").isEqualTo("000");
	}

	@Test
	void theViewShowsTheUrlOnlyOnceAKeyExists() throws Exception {
		Merchant m = payphoneMerchant();

		JsonNode before = json(view(m));
		assertThat(before.has("notificationUrl")).isFalse();
		assertThat(before.get("notificationUrlHint").asString()).contains("notification-key");

		String url = json(rotate(m)).get("notificationUrl").asString();

		assertThat(json(view(m)).get("notificationUrl").asString()).isEqualTo(url);
		view(m).andExpect(status().isOk()).andExpect(jsonPath("$.notificationUrlHint").doesNotExist());
		mvc.perform(get("/api/v1/tenants/{t}/gateways", m.tenant().getPublicId()).header("Authorization", bearer()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.content[0].notificationUrl").value(url));
	}

	@Test
	void rotatingAgainReplacesTheKeyAndTheOldOneStopsWorking() throws Exception {
		Merchant m = payphoneMerchant();
		String first = keyOf(json(rotate(m)).get("notificationUrl").asString());
		assertThat(answerCodeOf(first)).isEqualTo("000");

		String second = keyOf(json(rotate(m)).get("notificationUrl").asString());

		assertThat(second).isNotEqualTo(first).hasSize(43);
		assertThat(storedKey(m)).isEqualTo(second);
		assertThat(answerCodeOf(first)).as("the old key is dead at once").isEqualTo("666");
		assertThat(answerCodeOf(second)).isEqualTo("000");
	}

	@Test
	void everyGeneratedKeyIsUniqueAndLongEnough() throws Exception {
		Merchant m = payphoneMerchant();
		java.util.Set<String> keys = new java.util.HashSet<>();

		for (int i = 0; i < 20; i++) {
			String key = keyOf(json(rotate(m)).get("notificationUrl").asString());
			assertThat(key).matches("[A-Za-z0-9_-]{43}");
			keys.add(key);
		}

		assertThat(keys).hasSize(20);
	}

	@Test
	void aTenantOnlyReachesItsOwnGateway() throws Exception {
		Merchant a = payphoneMerchant();
		Merchant b = payphoneMerchant();
		String wrongTenant = "/api/v1/tenants/" + b.tenant().getPublicId() + "/gateways/" + a.tenantGateway().getPublicId();

		mvc.perform(post(wrongTenant + "/notification-key").header("Authorization", bearer()))
				.andExpect(status().isNotFound());
		assertThat(storedKey(a)).isNull();
		mvc.perform(post("/api/v1/tenants/" + UUID.randomUUID() + "/gateways/" + a.tenantGateway().getPublicId()
				+ "/notification-key").header("Authorization", bearer())).andExpect(status().isNotFound());
		mvc.perform(post("/api/v1/tenants/" + a.tenant().getPublicId() + "/gateways/" + UUID.randomUUID()
				+ "/notification-key").header("Authorization", bearer())).andExpect(status().isNotFound());
		assertThat(storedKey(a)).isNull();
		assertThat(storedKey(b)).isNull();
	}

	@Test
	void aPlatformTokenIsRequired() throws Exception {
		Merchant m = payphoneMerchant();
		String path = gatewayPath(m) + "/notification-key";

		mvc.perform(post(path)).andExpect(status().isUnauthorized());
		mvc.perform(post(path).header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
		mvc.perform(post(path).header("X-API-Key", m.apiKey())).andExpect(status().isUnauthorized());
		mvc.perform(post(path).header("Authorization", "Bearer " + adminTokens().tenantToken()))
				.andExpect(status().isForbidden());
		assertThat(storedKey(m)).as("nothing was generated").isNull();
	}

	@Test
	void aGatewayWhoseAdapterDoesNotDeclareTheCapabilityAnswers422AndShowsNothing() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);

		rotate(m).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.status").value(422))
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.emptyString())));

		assertThat(storedKey(m)).isNull();
		JsonNode shown = json(view(m));
		assertThat(shown.has("notificationUrl")).isFalse();
		assertThat(shown.has("notificationUrlHint")).isFalse();
	}

	@Test
	void aTenantThatSwitchedTheCapabilityOffGetsNo422BypassAndNoUrl() throws Exception {
		Merchant m = payphoneMerchant();
		String url = json(rotate(m)).get("notificationUrl").asString();
		assertThat(url).isNotBlank();

		disableCapability(m, "EXTERNAL_NOTIFICATION").andExpect(status().isOk());

		rotate(m).andExpect(status().isUnprocessableEntity());
		JsonNode shown = json(view(m));
		assertThat(shown.has("notificationUrl")).isFalse();
		assertThat(shown.has("notificationUrlHint")).isFalse();
	}

	@Test
	void theMerchantApiNeverExposesTheKeyOrTheUrl() throws Exception {
		Merchant base = merchant(ApiKeyScope.GATEWAYS_READ);
		Gateway payphone = gateways.findAll().stream().filter(g -> g.getCode().equals("PAYPHONE")).findFirst()
				.orElseGet(() -> gateways.saveAndFlush(Gateway.create("PAYPHONE", "PAYPHONE", null)));
		TenantGateway tg = tenantGateways.saveAndFlush(TenantGateway.create(base.tenant().getId(), payphone,
				cipher.encrypt("{\"token\":\"" + TOKEN + "\",\"storeId\":\"" + STORE + "\"}")));
		Merchant m = new Merchant(base.tenant(), base.apiKey(), payphone, tg, base.key());
		String url = json(rotate(m)).get("notificationUrl").asString();
		String key = keyOf(url);

		String raw = mvc.perform(get("/api/v1/merchant/gateways").header("X-API-Key", m.apiKey()))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat(raw).contains("PAYPHONE");
		assertThat(raw).doesNotContain(key).doesNotContain("notificationUrl").doesNotContain("notificationKey")
				.doesNotContain("notificationUrlHint").doesNotContain("billing.example.com")
				.doesNotContain("/api/v1/webhooks");
		// The widget never sees it either.
		Seeded s = seedOpenSession(m, "10.00");
		String widget = mvc.perform(get(RESULT).headers(widgetHeaders(s.token()))).andReturn().getResponse()
				.getContentAsString();
		assertThat(widget).doesNotContain(key).doesNotContain("webhooks");
	}

	@Test
	void theRotationResponseHoldsNoCredentials() throws Exception {
		Merchant m = payphoneMerchant();

		String raw = rotate(m).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat(raw).doesNotContain(TOKEN).doesNotContain(STORE).doesNotContain("credentials");
	}
}
