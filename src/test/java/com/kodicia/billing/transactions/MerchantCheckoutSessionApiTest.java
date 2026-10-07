package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public class MerchantCheckoutSessionApiTest extends TransactionsTestSupport {

	static final JsonMapper JSON = JsonMapper.builder().build();

	private ResultActions create(Merchant m, String body) throws Exception {
		return mvc.perform(post(SESSIONS).header(KEY_HEADER, m.apiKey()).contentType(MediaType.APPLICATION_JSON)
				.content(body));
	}

	private static String body(String code, String amount) {
		return "{\"externalId\":\"user-42\",\"amount\":" + amount + ",\"gatewayCode\":\"" + code + "\"}";
	}

	private Merchant creator() {
		return merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
	}

	@Test
	void createsSessionWithOneTimeTokenAndLocation() throws Exception {
		Merchant m = creator();
		String json = create(m, "{\"externalId\":\"user-42\",\"amount\":19.5,\"description\":\"Pro plan\","
				+ "\"gatewayCode\":\"" + m.code() + "\",\"metadata\":{\"plan\":\"pro\",\"seats\":3,\"nested\":{\"a\":[1,2]}}}")
				.andExpect(status().isCreated())
				.andExpect(header().string("Location", org.hamcrest.Matchers.startsWith(SESSIONS + "/")))
				.andExpect(jsonPath("$.publicId").exists()).andExpect(jsonPath("$.externalId").value("user-42"))
				.andExpect(jsonPath("$.amount").value(19.5)).andExpect(jsonPath("$.currency").value("USD"))
				.andExpect(jsonPath("$.description").value("Pro plan"))
				.andExpect(jsonPath("$.gatewayCode").value(m.code())).andExpect(jsonPath("$.status").value("OPEN"))
				.andExpect(jsonPath("$.expiresAt").exists()).andExpect(jsonPath("$.createdAt").exists())
				.andExpect(jsonPath("$.token").isString()).andExpect(jsonPath("$.metadata.plan").value("pro"))
				.andExpect(jsonPath("$.metadata.nested.a[1]").value(2)).andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.tokenHash").doesNotExist()).andReturn().getResponse().getContentAsString();
		JsonNode node = JSON.readTree(json);
		String token = node.get("token").asString();

		// Stored only as SHA-256 hash.
		String stored = jdbc.queryForObject("select token_hash from checkout_sessions where public_id = ?",
				String.class, java.util.UUID.fromString(node.get("publicId").asString()));
		assertThat(stored).isEqualTo(ApiKeySecrets.hash(token)).isNotEqualTo(token);
		assertThat(jdbc.queryForObject("select count(*) from checkout_sessions where token_hash = ?", Integer.class,
				token)).isZero();
	}

	@Test
	void tokenIsNeverReturnedAgain() throws Exception {
		Merchant m = creator();
		String json = create(m, body(m.code(), "10.00")).andExpect(status().isCreated()).andReturn().getResponse()
				.getContentAsString();
		JsonNode node = JSON.readTree(json);
		String publicId = node.get("publicId").asString();
		String token = node.get("token").asString();
		String read = mvc.perform(get(SESSIONS + "/" + publicId).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.token").doesNotExist())
				.andExpect(jsonPath("$.publicId").value(publicId)).andReturn().getResponse().getContentAsString();
		assertThat(read).doesNotContain(token).doesNotContain(ApiKeySecrets.hash(token));
	}

	@Test
	void amountIsNormalizedToTwoDecimals() throws Exception {
		Merchant m = creator();
		create(m, body(m.code(), "10")).andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("select amount from checkout_sessions", java.math.BigDecimal.class))
				.isEqualByComparingTo("10.00");
		assertThat(sessions.findAll().get(0).getAmount().scale()).isEqualTo(2);
	}

	@Test
	void tenantIsDerivedFromTheKeyNeverFromTheBody() throws Exception {
		Merchant m = creator();
		Merchant other = creator();
		create(m, "{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + m.code() + "\",\"tenantId\":"
				+ other.tenant().getId() + ",\"tenantPublicId\":\"" + other.tenant().getPublicId() + "\"}")
				.andExpect(status().isCreated());
		assertThat(sessions.findAll()).singleElement()
				.satisfies(s -> assertThat(s.getTenantId()).isEqualTo(m.tenant().getId()));
	}

	@Test
	void defaultExpiryIs900SecondsAndCustomExpiryIsHonoured() throws Exception {
		Merchant m = creator();
		Instant before = Instant.now();
		String json = create(m, body(m.code(), "5")).andReturn().getResponse().getContentAsString();
		Instant expires = Instant.parse(JSON.readTree(json).get("expiresAt").asString());
		assertThat(Duration.between(before, expires).toSeconds()).isBetween(899L, 901L);

		String custom = create(m, "{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + m.code()
				+ "\",\"expiresInSeconds\":3600}").andReturn().getResponse().getContentAsString();
		Instant customExpires = Instant.parse(JSON.readTree(custom).get("expiresAt").asString());
		assertThat(Duration.between(before, customExpires).toSeconds()).isBetween(3599L, 3601L);
	}

	@Test
	void externalIdIsNotUnique() throws Exception {
		Merchant m = creator();
		create(m, body(m.code(), "5")).andExpect(status().isCreated());
		create(m, body(m.code(), "5")).andExpect(status().isCreated());
		assertThat(sessions.count()).isEqualTo(2);
	}

	@Test
	void authenticationAndScopeAreEnforced() throws Exception {
		Merchant readOnly = merchant(ApiKeyScope.TRANSACTIONS_READ);
		create(readOnly, body(readOnly.code(), "5")).andExpect(status().isForbidden());
		mvc.perform(post(SESSIONS).contentType(MediaType.APPLICATION_JSON).content(body("X", "5")))
				.andExpect(status().isUnauthorized());
		assertThat(sessions.count()).isZero();
	}

	@Test
	void validationErrorsAre400() throws Exception {
		Merchant m = creator();
		String c = m.code();
		String tooLongExternal = "x".repeat(101);
		for (String bad : new String[] { "{\"amount\":5,\"gatewayCode\":\"" + c + "\"}",
				"{\"externalId\":\"x\",\"gatewayCode\":\"" + c + "\"}",
				"{\"externalId\":\"x\",\"amount\":5}",
				"{\"externalId\":\"" + tooLongExternal + "\",\"amount\":5,\"gatewayCode\":\"" + c + "\"}",
				body(c, "0"), body(c, "-1"), body(c, "0.001"), body(c, "10.005"), body(c, "99999999999.00"),
				"{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + c + "\",\"expiresInSeconds\":59}",
				"{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + c + "\",\"expiresInSeconds\":3601}",
				"{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + c + "\",\"metadata\":[1,2]}",
				"{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + c + "\",\"metadata\":\"text\"}",
				"{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + c + "\",\"metadata\":{\"big\":\""
						+ "a".repeat(4100) + "\"}}" }) {
			create(m, bad).andExpect(status().isBadRequest());
		}
		assertThat(sessions.count()).isZero();
	}

	@Test
	void metadataOfExactlyFourKilobytesIsAcceptedAndOneMoreByteIsRejected() throws Exception {
		Merchant m = creator();
		// {"d":"<n>"} has 8 bytes of structure.
		String fits = "a".repeat(4096 - 8);
		create(m, "{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + m.code() + "\",\"metadata\":{\"d\":\""
				+ fits + "\"}}").andExpect(status().isCreated());
		create(m, "{\"externalId\":\"x\",\"amount\":5,\"gatewayCode\":\"" + m.code() + "\",\"metadata\":{\"d\":\""
				+ fits + "b\"}}").andExpect(status().isBadRequest());
	}

	@Test
	void unknownInactiveDisabledOrForeignGatewayIs409() throws Exception {
		Merchant m = creator();
		create(m, body("NOPE", "5")).andExpect(status().isConflict());

		var inactive = newGateway();
		enable(m.tenant(), inactive);
		inactive.deactivate();
		gateways.saveAndFlush(inactive);
		create(m, body(inactive.getCode(), "5")).andExpect(status().isConflict());

		var disabled = newGateway();
		var tg = enable(m.tenant(), disabled);
		tg.disable();
		tenantGateways.saveAndFlush(tg);
		create(m, body(disabled.getCode(), "5")).andExpect(status().isConflict())
				.andExpect(jsonPath("$.status").value(409));

		Merchant other = creator();
		create(m, body(other.code(), "5")).andExpect(status().isConflict());
		assertThat(sessions.count()).isZero();
	}

	@Test
	void singleTransactionMaximumBoundary() throws Exception {
		Merchant m = creator();
		setLimits(m, "100.00", null, null);
		create(m, body(m.code(), "100.00")).andExpect(status().isCreated());
		create(m, body(m.code(), "100.01")).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.status").value(422))
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("maxTransactionAmount")));
	}

	@Test
	void monthlyCountBoundaryCountsOnlyPendingAndApproved() throws Exception {
		Merchant m = creator();
		setLimits(m, null, 3, null);
		Instant now = Instant.now();
		seedTransaction(m, "a", "1.00", TransactionStatus.PENDING, now);
		seedTransaction(m, "b", "1.00", TransactionStatus.APPROVED, now);
		seedTransaction(m, "c", "1.00", TransactionStatus.DECLINED, now);
		seedTransaction(m, "d", "1.00", TransactionStatus.FAILED, now);
		create(m, body(m.code(), "1.00")).andExpect(status().isCreated());
		seedTransaction(m, "e", "1.00", TransactionStatus.APPROVED, now);
		create(m, body(m.code(), "1.00")).andExpect(status().isUnprocessableContent()).andExpect(
				jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("monthlyTransactionCountLimit")));
	}

	@Test
	void monthlyAmountBoundaryCountsTheNewAmount() throws Exception {
		Merchant m = creator();
		setLimits(m, null, null, "100.00");
		seedTransaction(m, "a", "60.00", TransactionStatus.APPROVED, Instant.now());
		seedTransaction(m, "b", "30.00", TransactionStatus.DECLINED, Instant.now());
		create(m, body(m.code(), "40.00")).andExpect(status().isCreated());
		create(m, body(m.code(), "40.01")).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.detail")
				.value(org.hamcrest.Matchers.containsString("monthlyTransactionAmountLimit")));
	}

	@Test
	void otherTenantsAndPreviousMonthsDoNotCount() throws Exception {
		Merchant m = creator();
		Merchant other = creator();
		setLimits(m, null, 1, "10.00");
		seedTransaction(other, "x", "10.00", TransactionStatus.APPROVED, Instant.now());
		seedTransaction(m, "old", "10.00", TransactionStatus.APPROVED, Instant.now().minus(Duration.ofDays(40)));
		create(m, body(m.code(), "10.00")).andExpect(status().isCreated());
	}

	@Test
	void monthBoundaryUsesGuayaquilTime() throws Exception {
		Merchant m = creator();
		setLimits(m, null, 1, null);
		ZonedDateTime monthStart = ZonedDateTime.now(com.kodicia.billing.configurations.domain.BillingConstants.ZONE)
				.withDayOfMonth(1).toLocalDate()
				.atStartOfDay(com.kodicia.billing.configurations.domain.BillingConstants.ZONE);
		// One second before the month started in Guayaquil: previous month, not counted.
		seedTransaction(m, "prev", "1.00", TransactionStatus.APPROVED, monthStart.toInstant().minusSeconds(1));
		create(m, body(m.code(), "1.00")).andExpect(status().isCreated());
		// Exactly at the start: current month, counted.
		seedTransaction(m, "cur", "1.00", TransactionStatus.APPROVED, monthStart.toInstant());
		create(m, body(m.code(), "1.00")).andExpect(status().isUnprocessableContent());
	}

	@Test
	void readsOwnSessionAndHidesForeignOnes() throws Exception {
		Merchant m = creator();
		Merchant other = creator();
		var seeded = seedOpenSession(m, "12.00");
		String path = SESSIONS + "/" + seeded.session().getPublicId();
		mvc.perform(get(path).header(KEY_HEADER, m.apiKey())).andExpect(status().isOk())
				.andExpect(jsonPath("$.externalId").value("order-1")).andExpect(jsonPath("$.gatewayCode").value(m.code()))
				.andExpect(jsonPath("$.currency").value("USD")).andExpect(jsonPath("$.metadata.plan").value("pro"))
				.andExpect(jsonPath("$.status").value("OPEN"));
		mvc.perform(get(path).header(KEY_HEADER, other.apiKey())).andExpect(status().isNotFound());
		mvc.perform(get(SESSIONS + "/" + java.util.UUID.randomUUID()).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isNotFound());
	}

	@Test
	void readRequiresReadScope() throws Exception {
		Merchant createOnly = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		var seeded = seedOpenSession(createOnly, "12.00");
		mvc.perform(get(SESSIONS + "/" + seeded.session().getPublicId()).header(KEY_HEADER, createOnly.apiKey()))
				.andExpect(status().isForbidden());
	}

	@Test
	void expiredOpenSessionIsReportedAsExpired() throws Exception {
		Merchant m = creator();
		var seeded = seedSession(m, "5.00", Instant.now().minusSeconds(5));
		mvc.perform(get(SESSIONS + "/" + seeded.session().getPublicId()).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
	}

	@Test
	void deleteAndPatchAreNotSupported() throws Exception {
		Merchant m = creator();
		var seeded = seedOpenSession(m, "5.00");
		String path = SESSIONS + "/" + seeded.session().getPublicId();
		mvc.perform(delete(path).header(KEY_HEADER, m.apiKey())).andExpect(status().isMethodNotAllowed());
		mvc.perform(patch(path).header(KEY_HEADER, m.apiKey()).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isMethodNotAllowed());
	}
}
