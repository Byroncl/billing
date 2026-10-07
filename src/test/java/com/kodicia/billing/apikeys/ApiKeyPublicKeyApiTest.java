package com.kodicia.billing.apikeys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The public key of an API key over the real stack and the real platform authentication: shown on create and read,
 * rotated by the admin endpoint (platform token only) without touching the secret or any other setting.
 */
@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.transaction.annotation.Transactional
@Import(AdminTokens.class)
public class ApiKeyPublicKeyApiTest {

	static final String PK_PATTERN = "kod_pk_[A-Za-z0-9_-]{24}";
	static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	MockMvc mvc;
	@Autowired
	AdminTokens admin;
	@Autowired
	TenantRepository tenants;
	@Autowired
	ApiKeyRepository keys;

	Tenant tenant;
	Tenant other;

	@BeforeEach
	void seed() {
		tenant = tenants.saveAndFlush(
				Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
		other = tenants.saveAndFlush(
				Tenant.create("Other", "other-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
	}

	private String base(Tenant t) {
		return "/api/v1/tenants/" + t.getPublicId() + "/api-keys";
	}

	private JsonNode create(Tenant t, String body) throws Exception {
		MvcResult r = mvc.perform(post(base(t)).header("Authorization", admin.bearer())
				.contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated()).andReturn();
		return JSON.readTree(r.getResponse().getContentAsString());
	}

	private JsonNode createStandard(Tenant t) throws Exception {
		return create(t, "{\"name\":\"ci\",\"scopes\":[\"transactions:read\"],\"allowedIps\":[\"10.0.0.0/8\"],"
				+ "\"expiresAt\":\"2099-01-01T00:00:00Z\"}");
	}

	private JsonNode rotate(Tenant t, String keyPublicId) throws Exception {
		MvcResult r = mvc.perform(post(base(t) + "/" + keyPublicId + "/public-key").header("Authorization",
				admin.bearer())).andExpect(status().isOk()).andReturn();
		return JSON.readTree(r.getResponse().getContentAsString());
	}

	// ---- create and read ----

	@Test
	void createShowsAWellFormedUniquePublicKeyNextToTheOneTimeSecret() throws Exception {
		JsonNode a = createStandard(tenant);
		JsonNode b = createStandard(tenant);

		assertThat(a.get("publicKey").asString()).matches(PK_PATTERN);
		assertThat(b.get("publicKey").asString()).matches(PK_PATTERN).isNotEqualTo(a.get("publicKey").asString());
		assertThat(a.get("secret").asString()).startsWith("kod_").doesNotStartWith("kod_pk_");
		assertThat(keys.findByPublicKey(a.get("publicKey").asString())).isPresent();
	}

	@Test
	void readAndListShowThePublicKeyButNeverTheSecretAgain() throws Exception {
		JsonNode created = createStandard(tenant);
		String id = created.get("publicId").asString();
		String pk = created.get("publicKey").asString();
		String secret = created.get("secret").asString();

		String one = mvc.perform(get(base(tenant) + "/" + id).header("Authorization", admin.bearer()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.publicKey").value(pk))
				.andExpect(jsonPath("$.secret").doesNotExist()).andReturn().getResponse().getContentAsString();
		String list = mvc.perform(get(base(tenant)).header("Authorization", admin.bearer()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.content[0].publicKey").value(pk))
				.andExpect(jsonPath("$.content[0].secret").doesNotExist()).andReturn().getResponse()
				.getContentAsString();
		assertThat(one).doesNotContain(secret);
		assertThat(list).doesNotContain(secret);
	}

	// ---- rotation ----

	@Test
	void rotationChangesOnlyThePublicKeyAndKillsTheOldOne() throws Exception {
		JsonNode created = createStandard(tenant);
		String id = created.get("publicId").asString();
		String oldKey = created.get("publicKey").asString();
		String secret = created.get("secret").asString();

		JsonNode rotated = rotate(tenant, id);

		String newKey = rotated.get("publicKey").asString();
		assertThat(newKey).matches(PK_PATTERN).isNotEqualTo(oldKey);
		for (String same : new String[] { "publicId", "tenantPublicId", "name", "keyPrefix", "active", "expiresAt",
				"lastUsedAt", "createdAt" }) {
			assertThat(rotated.get(same)).as(same).isEqualTo(created.get(same));
		}
		assertThat(rotated.get("scopes")).isEqualTo(created.get("scopes"));
		assertThat(rotated.get("allowedIps")).isEqualTo(created.get("allowedIps"));
		assertThat(rotated.has("secret")).isFalse();
		assertThat(rotated.toString()).doesNotContain(secret).doesNotContain("keyHash");

		// The old public key stops working at once; the new one resolves to the same key.
		assertThat(keys.findByPublicKey(oldKey)).isEmpty();
		ApiKey stored = keys.findByPublicKey(newKey).orElseThrow();
		assertThat(stored.getPublicId().toString()).isEqualTo(id);
		assertThat(stored.getKeyHash()).isEqualTo(ApiKeySecrets.hash(secret));
		// The SECRET is untouched: it still authenticates on the merchant API.
		mvc.perform(get("/api/v1/merchant/transactions").header("X-API-Key", secret)
				.header("X-Forwarded-For", "10.1.2.3").with(request -> {
					request.setRemoteAddr("10.1.2.3");
					return request;
				})).andExpect(status().isOk());
		// The read model shows the new key too.
		mvc.perform(get(base(tenant) + "/" + id).header("Authorization", admin.bearer()))
				.andExpect(jsonPath("$.publicKey").value(newKey));
	}

	@Test
	void everyRotationProducesADifferentKey() throws Exception {
		String id = createStandard(tenant).get("publicId").asString();
		String first = rotate(tenant, id).get("publicKey").asString();
		String second = rotate(tenant, id).get("publicKey").asString();

		assertThat(second).isNotEqualTo(first);
		assertThat(keys.findByPublicKey(first)).isEmpty();
		assertThat(keys.findByPublicKey(second)).isPresent();
	}

	@Test
	void rotationGivesAKeyCreatedBeforeV15ItsFirstPublicKey() throws Exception {
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		ApiKey legacyShape = ApiKey.create(tenant.getId(), "old", Set.of(ApiKeyScope.USERS_READ), null, g.prefix(),
				g.hash(), Set.of(), "kod_pk_placeholderplaceholder01");
		// Simulates a row created before V15: the factory no longer allows a key without a public key.
		ReflectionTestUtils.setField(legacyShape, "publicKey", null);
		ApiKey legacy = keys.saveAndFlush(legacyShape);
		assertThat(legacy.getPublicKey()).isNull();

		JsonNode rotated = rotate(tenant, legacy.getPublicId().toString());

		assertThat(rotated.get("publicKey").asString()).matches(PK_PATTERN);
		assertThat(keys.findById(legacy.getId()).orElseThrow().getKeyHash()).isEqualTo(g.hash());
	}

	@Test
	void unknownKeyOrTenantIs404() throws Exception {
		String id = createStandard(tenant).get("publicId").asString();

		mvc.perform(post(base(tenant) + "/" + UUID.randomUUID() + "/public-key").header("Authorization",
				admin.bearer())).andExpect(status().isNotFound());
		mvc.perform(post("/api/v1/tenants/" + UUID.randomUUID() + "/api-keys/" + id + "/public-key")
				.header("Authorization", admin.bearer())).andExpect(status().isNotFound());
	}

	@Test
	void aKeyOfAnotherTenantIs404AndIsLeftUntouched() throws Exception {
		JsonNode created = createStandard(tenant);
		String id = created.get("publicId").asString();
		String pk = created.get("publicKey").asString();

		mvc.perform(post(base(other) + "/" + id + "/public-key").header("Authorization", admin.bearer()))
				.andExpect(status().isNotFound());

		assertThat(keys.findByPublicKey(pk)).isPresent();
	}

	// ---- authentication ----

	@Test
	void rotationNeedsAPlatformTokenMissingIs401TenantTokenIs403() throws Exception {
		JsonNode created = createStandard(tenant);
		String id = created.get("publicId").asString();
		String pk = created.get("publicKey").asString();
		String url = base(tenant) + "/" + id + "/public-key";

		mvc.perform(post(url)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.status").value(401));
		mvc.perform(post(url).header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
		mvc.perform(post(url).header("Authorization", "Bearer " + admin.tenantToken()))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value(403));
		// A merchant secret key is not an admin credential either.
		mvc.perform(post(url).header("X-API-Key", created.get("secret").asString()))
				.andExpect(status().isUnauthorized());

		assertThat(keys.findByPublicKey(pk)).as("none of the rejected calls rotated the key").isPresent();
	}
}
