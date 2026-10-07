package com.kodicia.billing.configurations.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

/** End-to-end flow over the real stack and database (no mocks): defaults, upsert create/update, isolation. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(AdminAuthTestConfig.class)
class ConfigurationsFlowTest {

	@Autowired
	MockMvc mvc;
	@Autowired
	JdbcTemplate jdbc;

	/** MockMvc commits for real: remove what this test created so other tests see a clean tenants table. */
	@AfterEach
	void cleanUp() {
		String own = "select id from tenants where slug like 'cfg-%'";
		jdbc.update("delete from tenant_settings where tenant_id in (" + own + ")");
		jdbc.update("delete from tenant_limits where tenant_id in (" + own + ")");
		jdbc.update("delete from tenants where slug like 'cfg-%'");
	}

	private String newTenant() throws Exception {
		String slug = "cfg-" + UUID.randomUUID().toString().substring(0, 8);
		String body = mvc.perform(post("/api/v1/tenants").contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Cfg\",\"slug\":\"" + slug + "\",\"email\":\"" + slug + "@t.com\"}"))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		JsonNode json = JsonMapper.builder().build().readTree(body);
		return json.get("publicId").asString();
	}

	@Test
	void settingsDefaultsThenCreateThenUpdateBumpsVersion() throws Exception {
		String t = newTenant();
		String url = "/api/v1/tenants/" + t + "/settings";

		mvc.perform(get(url)).andExpect(status().isOk()).andExpect(jsonPath("$.webhookUrl").value((Object) null))
				.andExpect(jsonPath("$.version").value((Object) null));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON)
				.content("{\"webhookUrl\":\"https://hooks.test/a\",\"notificationEmail\":\"ops@t.com\"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0))
				.andExpect(jsonPath("$.webhookUrl").value("https://hooks.test/a"));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"notificationEmail\":\"b@t.com\"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
				.andExpect(jsonPath("$.webhookUrl").value((Object) null));
		mvc.perform(get(url)).andExpect(jsonPath("$.notificationEmail").value("b@t.com"))
				.andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.tenantPublicId").value(t));
	}

	@Test
	void allowedOriginsRoundTripNormalizeReplaceAndClear() throws Exception {
		String t = newTenant();
		String url = "/api/v1/tenants/" + t + "/settings";

		mvc.perform(get(url)).andExpect(jsonPath("$.allowedOrigins").isArray())
				.andExpect(jsonPath("$.allowedOrigins").isEmpty());
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(
				"{\"allowedOrigins\":[\"HTTPS://Shop.Example.com\",\"https://shop.example.com:443\",\"http://localhost:3000\"]}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.allowedOrigins.length()").value(2))
				.andExpect(jsonPath("$.allowedOrigins[0]").value("http://localhost:3000"))
				.andExpect(jsonPath("$.allowedOrigins[1]").value("https://shop.example.com"));
		mvc.perform(get(url)).andExpect(jsonPath("$.allowedOrigins.length()").value(2))
				.andExpect(jsonPath("$.allowedOrigins[1]").value("https://shop.example.com"));

		// PUT is a full replacement: omitting the field clears it, as does null or [].
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"allowedOrigins\":[\"https://a.example.com\"]}"))
				.andExpect(jsonPath("$.allowedOrigins.length()").value(1));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"notificationEmail\":\"b@t.com\"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.allowedOrigins").isEmpty());
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"allowedOrigins\":[\"https://a.example.com\"]}"))
				.andExpect(jsonPath("$.allowedOrigins.length()").value(1));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"allowedOrigins\":[]}"))
				.andExpect(jsonPath("$.allowedOrigins").isEmpty());
		mvc.perform(get(url)).andExpect(jsonPath("$.allowedOrigins").isEmpty());
	}

	@Test
	void invalidAllowedOriginsAre400NameTheValueAndKeepStoredOnes() throws Exception {
		String t = newTenant();
		String url = "/api/v1/tenants/" + t + "/settings";
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"allowedOrigins\":[\"https://keep.example.com\"]}"))
				.andExpect(status().isOk());

		for (String bad : new String[] { "https://*.example.com", "https://example.com/path", "http://example.com",
				"example.com", "https://example.com/", "ftp://example.com" }) {
			mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON)
					.content("{\"allowedOrigins\":[\"https://ok.example.com\",\"" + bad + "\"]}"))
					.andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(
							org.hamcrest.Matchers.containsString(bad)));
		}
		String tooMany = java.util.stream.IntStream.range(0, 21).mapToObj(i -> "\"https://s" + i + ".example.com\"")
				.collect(java.util.stream.Collectors.joining(","));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"allowedOrigins\":[" + tooMany + "]}"))
				.andExpect(status().isBadRequest());
		mvc.perform(get(url)).andExpect(jsonPath("$.allowedOrigins.length()").value(1))
				.andExpect(jsonPath("$.allowedOrigins[0]").value("https://keep.example.com"));
	}

	@Test
	void allowedOriginsOfOneTenantDoNotAppearInAnother() throws Exception {
		String a = newTenant();
		String b = newTenant();
		mvc.perform(put("/api/v1/tenants/" + a + "/settings").contentType(MediaType.APPLICATION_JSON)
				.content("{\"allowedOrigins\":[\"https://a.example.com\"]}")).andExpect(status().isOk());

		mvc.perform(get("/api/v1/tenants/" + b + "/settings")).andExpect(jsonPath("$.allowedOrigins").isEmpty());
	}

	@Test
	void limitsDefaultsThenCreateThenUpdateAndCrossFieldRuleKeepsStoredValues() throws Exception {
		String t = newTenant();
		String url = "/api/v1/tenants/" + t + "/limits";

		mvc.perform(get(url)).andExpect(status().isOk()).andExpect(jsonPath("$.currency").value("USD"))
				.andExpect(jsonPath("$.maxTransactionAmount").value((Object) null));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(
				"{\"maxTransactionAmount\":100,\"monthlyTransactionCountLimit\":10,\"monthlyTransactionAmountLimit\":1000.5}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0))
				.andExpect(jsonPath("$.maxTransactionAmount").value(100.0))
				.andExpect(jsonPath("$.monthlyTransactionAmountLimit").value(1000.5));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON)
				.content("{\"maxTransactionAmount\":2000.00,\"monthlyTransactionAmountLimit\":1000.00}"))
				.andExpect(status().isBadRequest());
		mvc.perform(get(url)).andExpect(jsonPath("$.version").value(0))
				.andExpect(jsonPath("$.maxTransactionAmount").value(100.0));
		mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"monthlyTransactionCountLimit\":5}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
				.andExpect(jsonPath("$.maxTransactionAmount").value((Object) null))
				.andExpect(jsonPath("$.monthlyTransactionCountLimit").value(5));
	}

	@Test
	void tenantsAreIsolatedAndUnknownTenantIs404() throws Exception {
		String a = newTenant();
		String b = newTenant();
		mvc.perform(put("/api/v1/tenants/" + a + "/settings").contentType(MediaType.APPLICATION_JSON)
				.content("{\"webhookUrl\":\"https://hooks.test/a\"}")).andExpect(status().isOk());

		mvc.perform(get("/api/v1/tenants/" + b + "/settings")).andExpect(status().isOk())
				.andExpect(jsonPath("$.webhookUrl").value((Object) null));
		String unknown = UUID.randomUUID().toString();
		for (String path : new String[] { "settings", "limits" }) {
			mvc.perform(get("/api/v1/tenants/" + unknown + "/" + path)).andExpect(status().isNotFound());
			mvc.perform(put("/api/v1/tenants/" + unknown + "/" + path).contentType(MediaType.APPLICATION_JSON)
					.content("{}")).andExpect(status().isNotFound());
		}
	}

	@Test
	void deleteIsNotAllowed() throws Exception {
		String t = newTenant();
		mvc.perform(delete("/api/v1/tenants/" + t + "/settings")).andExpect(status().isMethodNotAllowed());
		mvc.perform(delete("/api/v1/tenants/" + t + "/limits")).andExpect(status().isMethodNotAllowed());
	}
}
