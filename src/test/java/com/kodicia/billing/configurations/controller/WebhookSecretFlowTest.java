package com.kodicia.billing.configurations.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import java.time.Instant;
import com.kodicia.billing.auth.AdminAuthTestConfig;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The webhook secret endpoint over the real stack: one-time reveal, rotation, encryption at rest, no leaks. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminAuthTestConfig.class)
class WebhookSecretFlowTest {

	@Autowired
	MockMvc mvc;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	CredentialsCipher cipher;

	private final JsonMapper json = JsonMapper.builder().build();

	@AfterEach
	void cleanUp() {
		String own = "select id from tenants where slug like 'whs-%'";
		jdbc.update("delete from tenant_settings where tenant_id in (" + own + ")");
		jdbc.update("delete from tenants where slug like 'whs-%'");
	}

	private String newTenant() throws Exception {
		String slug = "whs-" + UUID.randomUUID().toString().substring(0, 8);
		String body = mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Whs\",\"slug\":\"" + slug + "\",\"email\":\"" + slug + "@t.com\"}"))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return json.readTree(body).get("publicId").asString();
	}

	private JsonNode rotate(String tenant) throws Exception {
		String body = mvc.perform(post("/api/v1/tenants/" + tenant + "/settings/webhook-secret"))
				.andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.secret").isNotEmpty()).andExpect(jsonPath("$.createdAt").isNotEmpty())
				.andReturn().getResponse().getContentAsString();
		return json.readTree(body);
	}

	private String storedCiphertext(String tenant) {
		return jdbc.queryForObject("select s.webhook_secret_encrypted from tenant_settings s "
				+ "join tenants t on t.id = s.tenant_id where t.public_id = ?", String.class, UUID.fromString(tenant));
	}

	@Test
	void settingsReportNotConfiguredUntilASecretIsGenerated() throws Exception {
		String t = newTenant();
		mvc.perform(get("/api/v1/tenants/" + t + "/settings")).andExpect(status().isOk())
				.andExpect(jsonPath("$.webhookSecretConfigured").value(false));
		rotate(t);
		mvc.perform(get("/api/v1/tenants/" + t + "/settings")).andExpect(jsonPath("$.webhookSecretConfigured").value(true));
	}

	@Test
	void generatesAWhsecSecretRevealedOnceWithACreationInstantAndCreatesTheRowLazily() throws Exception {
		String t = newTenant();
		JsonNode created = rotate(t);

		String secret = created.get("secret").asString();
		assertThat(secret).startsWith("whsec_").hasSizeGreaterThanOrEqualTo(6 + 40);
		assertThat(Instant.parse(created.get("createdAt").asString())).isBeforeOrEqualTo(Instant.now());
		assertThat(created.propertyNames()).hasSize(2);
	}

	@Test
	void theSecretIsNeverReturnedAgainByGetOrPut() throws Exception {
		String t = newTenant();
		String secret = rotate(t).get("secret").asString();
		String url = "/api/v1/tenants/" + t + "/settings";

		String got = mvc.perform(get(url)).andExpect(status().isOk()).andExpect(jsonPath("$.secret").doesNotExist())
				.andExpect(jsonPath("$.webhookSecretConfigured").value(true)).andReturn().getResponse()
				.getContentAsString();
		String put = mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON)
				.content("{\"webhookUrl\":\"https://hooks.test/a\"}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.secret").doesNotExist()).andExpect(jsonPath("$.webhookSecretConfigured").value(true))
				.andReturn().getResponse().getContentAsString();

		assertThat(got).doesNotContain(secret).doesNotContain("webhookSecretEncrypted");
		assertThat(put).doesNotContain(secret).doesNotContain("webhookSecretEncrypted");
		assertThat(got).doesNotContain(storedCiphertext(t));
	}

	@Test
	void aPutThatClearsTheUrlKeepsTheSecretConfigured() throws Exception {
		String t = newTenant();
		rotate(t);
		String before = storedCiphertext(t);
		mvc.perform(put("/api/v1/tenants/" + t + "/settings").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.webhookSecretConfigured").value(true));
		assertThat(storedCiphertext(t)).isEqualTo(before);
	}

	@Test
	void rotatingReplacesTheSecretAndEachOneIsRandom() throws Exception {
		String t = newTenant();
		String first = rotate(t).get("secret").asString();
		String firstCipher = storedCiphertext(t);
		String second = rotate(t).get("secret").asString();
		String secondCipher = storedCiphertext(t);

		assertThat(second).isNotEqualTo(first);
		assertThat(secondCipher).isNotEqualTo(firstCipher);
		assertThat(cipher.decrypt(secondCipher)).isEqualTo(second);
		assertThat(cipher.decrypt(secondCipher)).isNotEqualTo(first);
	}

	@Test
	void theSecretIsStoredEncryptedAndDecryptsToTheRevealedValue() throws Exception {
		String t = newTenant();
		String secret = rotate(t).get("secret").asString();
		String stored = storedCiphertext(t);

		assertThat(stored).isNotBlank().doesNotContain(secret).doesNotContain("whsec_");
		assertThat(cipher.decrypt(stored)).isEqualTo(secret);
	}

	@Test
	void unknownTenantIs404ProblemDetailAndLeaksNothing() throws Exception {
		mvc.perform(post("/api/v1/tenants/" + UUID.randomUUID() + "/settings/webhook-secret"))
				.andExpect(status().isNotFound()).andExpect(jsonPath("$.secret").doesNotExist())
				.andExpect(jsonPath("$.status").value(404));
	}

	@Test
	void malformedTenantIdIs400() throws Exception {
		mvc.perform(post("/api/v1/tenants/not-a-uuid/settings/webhook-secret")).andExpect(status().is4xxClientError());
	}

	@Test
	void onlyPostIsAllowedOnTheSecretPath() throws Exception {
		String t = newTenant();
		String path = "/api/v1/tenants/" + t + "/settings/webhook-secret";
		mvc.perform(get(path)).andExpect(status().isMethodNotAllowed());
		mvc.perform(put(path)).andExpect(status().isMethodNotAllowed());
		mvc.perform(delete(path)).andExpect(status().isMethodNotAllowed());
	}
}
