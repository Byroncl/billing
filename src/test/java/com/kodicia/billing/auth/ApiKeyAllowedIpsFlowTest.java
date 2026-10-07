package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** End to end: allowedIps managed through the dashboard API and enforced on the merchant API. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import({ ApiKeyAllowedIpsFlowTest.Probe.class, AdminAuthTestConfig.class })
class ApiKeyAllowedIpsFlowTest {

	static final String PROBE = "/api/v1/merchant/allowed-ips-probe";

	@TestConfiguration
	static class Probe {

		@RestController
		static class ProbeController {

			@GetMapping(PROBE)
			String probe() {
				return MerchantContext.require().tenantPublicId().toString();
			}
		}
	}

	@Autowired
	MockMvc mvc;
	@Autowired
	TenantRepository tenants;
	@Autowired
	ApiKeyRepository keys;
	@Autowired
	EntityManager em;

	Tenant tenant;
	String base;

	@BeforeEach
	void seed() {
		tenant = tenants.saveAndFlush(Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null,
				UUID.randomUUID() + "@t.com"));
		base = "/api/v1/tenants/" + tenant.getPublicId() + "/api-keys";
	}

	private record Created(String publicId, String secret) {
	}

	private Created create(String allowedIpsJson) throws Exception {
		String body = "{\"name\":\"ci\",\"scopes\":[\"users:read\"]"
				+ (allowedIpsJson == null ? "" : ",\"allowedIps\":" + allowedIpsJson) + "}";
		String json = mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return new Created(JsonPath.read(json, "$.publicId"), JsonPath.read(json, "$.secret"));
	}

	private ResultActions patchKey(Created c, String body) throws Exception {
		return mvc.perform(patch(base + "/" + c.publicId()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions callFrom(Created c, String remoteAddr) throws Exception {
		return callFrom(c.secret(), remoteAddr, null);
	}

	private ResultActions callFrom(String secret, String remoteAddr, String forwardedFor) throws Exception {
		MockHttpServletRequestBuilder req = get(PROBE).header(ApiKeyAuthenticationFilter.HEADER, secret)
				.with(r -> {
					r.setRemoteAddr(remoteAddr);
					return r;
				});
		if (forwardedFor != null) {
			req = req.header("X-Forwarded-For", forwardedFor);
		}
		return mvc.perform(req);
	}

	// ---- management API

	@Test
	void createNormalizesCollapsesAndReturnsAllowedIpsSorted() throws Exception {
		mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(
				"{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"allowedIps\":[\"203.0.113.7\",\"2001:DB8::/32\","
						+ "\"10.1.2.3/8\",\"10.0.0.0/8\",\"203.0.113.7/32\"]}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.allowedIps.length()").value(3))
				.andExpect(jsonPath("$.allowedIps[0]").value("10.0.0.0/8"))
				.andExpect(jsonPath("$.allowedIps[1]").value("2001:db8::/32"))
				.andExpect(jsonPath("$.allowedIps[2]").value("203.0.113.7/32"));
	}

	@Test
	void createWithoutAllowedIpsReturnsEmptyArrayOnCreateGetAndList() throws Exception {
		Created c = create(null);
		mvc.perform(get(base + "/" + c.publicId())).andExpect(status().isOk())
				.andExpect(jsonPath("$.allowedIps").isArray()).andExpect(jsonPath("$.allowedIps.length()").value(0));
		mvc.perform(get(base)).andExpect(status().isOk()).andExpect(jsonPath("$.content[0].allowedIps").isArray());
	}

	@Test
	void allowedIpsArePersistedAndSurviveReload() throws Exception {
		Created c = create("[\"198.51.100.0/24\",\"::1\"]");
		em.flush();
		em.clear();
		ApiKey reloaded = keys.findAll().stream().filter(k -> k.getPublicId().toString().equals(c.publicId()))
				.findFirst().orElseThrow();
		assertThat(reloaded.getAllowedIps()).containsExactly("198.51.100.0/24", "::1/128");
	}

	@Test
	void invalidEntryIs400NamingTheOffendingValueAndStoresNothing() throws Exception {
		mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(
				"{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"allowedIps\":[\"10.0.0.1\",\"evil.example.com\"]}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("evil.example.com")));
		mvc.perform(get(base)).andExpect(jsonPath("$.content.length()").value(0));
	}

	@Test
	void moreThanTwentyDistinctEntriesIs400() throws Exception {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 1; i <= 21; i++) {
			sb.append(i > 1 ? "," : "").append("\"10.0.0.").append(i).append('"');
		}
		sb.append(']');
		mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"ci\",\"scopes\":[\"users:read\"],\"allowedIps\":" + sb + "}"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void patchAbsentOrNullKeepsEmptyArrayClearsReplaceReplaces() throws Exception {
		Created c = create("[\"10.0.0.0/8\"]");

		patchKey(c, "{\"name\":\"renamed\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.allowedIps[0]").value("10.0.0.0/8"));
		patchKey(c, "{\"allowedIps\":null}").andExpect(status().isOk())
				.andExpect(jsonPath("$.allowedIps[0]").value("10.0.0.0/8"));
		patchKey(c, "{\"allowedIps\":[\"203.0.113.9\"]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.allowedIps.length()").value(1))
				.andExpect(jsonPath("$.allowedIps[0]").value("203.0.113.9/32"));
		patchKey(c, "{\"allowedIps\":[]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.allowedIps.length()").value(0));
		mvc.perform(get(base + "/" + c.publicId())).andExpect(jsonPath("$.allowedIps.length()").value(0));
	}

	@Test
	void patchWithInvalidEntryIs400AndKeepsTheStoredList() throws Exception {
		Created c = create("[\"10.0.0.0/8\"]");
		patchKey(c, "{\"allowedIps\":[\"10.0.0.0/33\"]}").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("10.0.0.0/33")));
		mvc.perform(get(base + "/" + c.publicId())).andExpect(jsonPath("$.allowedIps[0]").value("10.0.0.0/8"));
	}

	// ---- enforcement on the merchant API

	@Test
	void emptyListMeansNoRestriction() throws Exception {
		Created c = create(null);
		callFrom(c, "198.51.100.200").andExpect(status().isOk());
		callFrom(c, "2001:db8::77").andExpect(status().isOk());
	}

	@Test
	void keyCreatedBeforeTheFeatureWithNoRowsKeepsWorking() throws Exception {
		Created c = create("[]");
		callFrom(c, "198.51.100.200").andExpect(status().isOk());
	}

	@Test
	void exactIpIsAcceptedAndNeighbourIsRejected() throws Exception {
		Created c = create("[\"203.0.113.7\"]");
		callFrom(c, "203.0.113.7").andExpect(status().isOk());
		callFrom(c, "203.0.113.8").andExpect(status().isForbidden());
	}

	@Test
	void cidrRangeInsideAndOutside() throws Exception {
		Created c = create("[\"198.51.100.0/24\"]");
		callFrom(c, "198.51.100.0").andExpect(status().isOk());
		callFrom(c, "198.51.100.255").andExpect(status().isOk());
		callFrom(c, "198.51.101.1").andExpect(status().isForbidden());
		callFrom(c, "127.0.0.1").andExpect(status().isForbidden());
	}

	@Test
	void anyEntryOfTheListCanMatch() throws Exception {
		Created c = create("[\"198.51.100.0/24\",\"203.0.113.7\",\"2001:db8::/32\"]");
		callFrom(c, "203.0.113.7").andExpect(status().isOk());
		callFrom(c, "198.51.100.9").andExpect(status().isOk());
		callFrom(c, "2001:db8:ffff::1").andExpect(status().isOk());
		callFrom(c, "203.0.113.6").andExpect(status().isForbidden());
	}

	@Test
	void ipv6RangesAreEnforced() throws Exception {
		Created c = create("[\"2001:db8::/32\"]");
		callFrom(c, "2001:db8:1234::1").andExpect(status().isOk());
		callFrom(c, "2001:db9::1").andExpect(status().isForbidden());
		callFrom(c, "203.0.113.7").andExpect(status().isForbidden());
	}

	@Test
	void ipv4MappedRemoteAddressMatchesIpv4Entry() throws Exception {
		Created c = create("[\"203.0.113.0/24\"]");
		callFrom(c, "::ffff:203.0.113.7").andExpect(status().isOk());
		callFrom(c, "0:0:0:0:0:ffff:cb00:7107").andExpect(status().isOk());
		callFrom(c, "::ffff:198.51.100.7").andExpect(status().isForbidden());
	}

	@Test
	void ipv4MappedEntryMatchesPlainIpv4Remote() throws Exception {
		Created c = create("[\"::ffff:203.0.113.7\"]");
		callFrom(c, "203.0.113.7").andExpect(status().isOk());
		callFrom(c, "203.0.113.8").andExpect(status().isForbidden());
	}

	@Test
	void forwardedForHeaderIsNeverTrusted() throws Exception {
		Created c = create("[\"203.0.113.7\"]");
		callFrom(c.secret(), "198.51.100.1", "203.0.113.7").andExpect(status().isForbidden());
		callFrom(c.secret(), "203.0.113.7", "198.51.100.1").andExpect(status().isOk());
		callFrom(c.secret(), "198.51.100.1", "203.0.113.7, 198.51.100.1").andExpect(status().isForbidden());
	}

	@Test
	void editingTheListTakesEffectOnTheNextRequest() throws Exception {
		Created c = create("[\"203.0.113.7\"]");
		callFrom(c, "198.51.100.1").andExpect(status().isForbidden());

		patchKey(c, "{\"allowedIps\":[\"198.51.100.0/24\"]}").andExpect(status().isOk());
		callFrom(c, "198.51.100.1").andExpect(status().isOk());
		callFrom(c, "203.0.113.7").andExpect(status().isForbidden());

		patchKey(c, "{\"allowedIps\":[]}").andExpect(status().isOk());
		callFrom(c, "203.0.113.7").andExpect(status().isOk());
		callFrom(c, "192.0.2.1").andExpect(status().isOk());
	}

	@Test
	void restrictionsAreIndependentPerKey() throws Exception {
		Created restricted = create("[\"203.0.113.7\"]");
		Created open = create(null);
		callFrom(restricted, "198.51.100.1").andExpect(status().isForbidden());
		callFrom(open, "198.51.100.1").andExpect(status().isOk());
	}

	@Test
	void disallowedIpIs403ProblemThatLeaksNeitherTheListNorTheClientAddress() throws Exception {
		Created c = create("[\"203.0.113.7\",\"10.20.30.0/24\"]");
		ResultActions r = callFrom(c.secret(), "198.51.100.77", "203.0.113.7");
		r.andExpect(status().isForbidden())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(403)).andExpect(jsonPath("$.title").exists())
				.andExpect(jsonPath("$.detail").exists());
		String body = r.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("203.0.113").doesNotContain("10.20.30").doesNotContain("198.51.100")
				.doesNotContain(c.secret()).doesNotContain("allowedIps");
		assertThat(r.andReturn().getResponse().getHeaderNames()).doesNotContain("X-Forwarded-For");
	}

	@Test
	void wrongKeyFromAnyIpIsStill401NotDisclosingTheRestriction() throws Exception {
		create("[\"203.0.113.7\"]");
		callFrom("kod_" + "x".repeat(43), "198.51.100.1", null).andExpect(status().isUnauthorized());
	}

	@Test
	void inactiveKeyFromDisallowedIpIs401() throws Exception {
		Created c = create("[\"203.0.113.7\"]");
		mvc.perform(post(base + "/" + c.publicId() + "/deactivate")).andExpect(status().isOk());
		callFrom(c, "198.51.100.1").andExpect(status().isUnauthorized());
	}

	@Test
	void rejectedIpDoesNotRecordKeyUsage() throws Exception {
		Created c = create("[\"203.0.113.7\"]");
		callFrom(c, "198.51.100.1").andExpect(status().isForbidden());
		em.clear();
		ApiKey blocked = keys.findAll().stream().filter(k -> k.getPublicId().toString().equals(c.publicId()))
				.findFirst().orElseThrow();
		assertThat(blocked.getLastUsedAt()).isNull();

		callFrom(c, "203.0.113.7").andExpect(status().isOk());
		em.clear();
		ApiKey used = keys.findAll().stream().filter(k -> k.getPublicId().toString().equals(c.publicId()))
				.findFirst().orElseThrow();
		assertThat(used.getLastUsedAt()).isNotNull();
	}
}
