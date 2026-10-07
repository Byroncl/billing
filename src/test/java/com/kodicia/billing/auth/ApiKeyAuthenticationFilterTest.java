package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.repository.ApiKeyRepository;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(ApiKeyAuthenticationFilterTest.Probe.class)
class ApiKeyAuthenticationFilterTest {

	static final String HEADER = "X-API-Key";
	static final String PING = "/api/v1/merchant/ping";

	@TestConfiguration
	static class Probe {

		@RestController
		static class ProbeController {

			@GetMapping("/api/v1/merchant/ping")
			String ping() {
				MerchantPrincipal p = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ);
				return p.tenantPublicId() + "|" + p.apiKeyId() + "|" + p.scopes().size();
			}

			@GetMapping("/api/v1/merchant/open")
			String open() {
				return MerchantContext.require().tenantPublicId().toString();
			}

			@GetMapping("/api/v1/other/ping")
			String other() {
				return "no-auth";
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
	String secret;
	ApiKey key;

	@BeforeEach
	void seed() {
		tenant = tenants.saveAndFlush(Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null,
				UUID.randomUUID() + "@t.com"));
		key = newKey(tenant, Set.of(ApiKeyScope.TRANSACTIONS_READ), null);
	}

	private ApiKey newKey(Tenant t, Set<ApiKeyScope> scopes, Instant expiresAt) {
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		secret = g.secret();
		return keys.saveAndFlush(ApiKey.create(t.getId(), "k", scopes, expiresAt, g.prefix(), g.hash(),
				Set.of(), new ApiKeySecrets().generatePublicKey()));
	}

	private ResultActions call(String path, String apiKey) throws Exception {
		var req = get(path);
		if (apiKey != null) {
			req = req.header(HEADER, apiKey);
		}
		return mvc.perform(req);
	}

	private void assertProblem(ResultActions r, int status) throws Exception {
		r.andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(status)).andExpect(jsonPath("$.title").exists())
				.andExpect(jsonPath("$.detail").exists());
		String body = r.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain(secret).doesNotContain(key.getKeyHash());
	}

	@Test
	void missingHeaderIs401() throws Exception {
		assertProblem(call(PING, null), 401);
	}

	@Test
	void blankHeaderIs401() throws Exception {
		assertProblem(call(PING, "   "), 401);
	}

	@Test
	void unknownKeyIs401() throws Exception {
		assertProblem(call(PING, "kod_" + "x".repeat(43)), 401);
	}

	@Test
	void inactiveKeyIs401() throws Exception {
		key.deactivate();
		keys.saveAndFlush(key);
		assertProblem(call(PING, secret), 401);
	}

	@Test
	void expiredKeyIs401() throws Exception {
		key = newKey(tenant, Set.of(ApiKeyScope.TRANSACTIONS_READ), Instant.now().minus(1, ChronoUnit.MINUTES));
		assertProblem(call(PING, secret), 401);
	}

	@Test
	void keyExpiringInTheFutureIsAccepted() throws Exception {
		key = newKey(tenant, Set.of(ApiKeyScope.TRANSACTIONS_READ), Instant.now().plus(1, ChronoUnit.HOURS));
		call(PING, secret).andExpect(status().isOk());
	}

	@Test
	void inactiveTenantIs401() throws Exception {
		tenant.deactivate();
		tenants.saveAndFlush(tenant);
		assertProblem(call(PING, secret), 401);
	}

	@Test
	void blockedTenantIs401() throws Exception {
		tenant.block();
		tenants.saveAndFlush(tenant);
		assertProblem(call(PING, secret), 401);
	}

	@Test
	void validKeyPassesAndExposesPrincipal() throws Exception {
		call(PING, secret).andExpect(status().isOk())
				.andExpect(content().string(tenant.getPublicId() + "|" + key.getId() + "|1"));
	}

	@Test
	void missingScopeIs403() throws Exception {
		key = newKey(tenant, Set.of(ApiKeyScope.TRANSACTIONS_CREATE), null);
		assertProblem(call(PING, secret), 403);
	}

	@Test
	void principalWithoutScopeCheckStillPasses() throws Exception {
		key = newKey(tenant, Set.of(ApiKeyScope.USERS_READ), null);
		call("/api/v1/merchant/open", secret).andExpect(status().isOk())
				.andExpect(content().string(tenant.getPublicId().toString()));
	}

	@Test
	void lastUsedAtIsUpdatedOnSuccessWithoutBumpingVersion() throws Exception {
		assertThat(key.getLastUsedAt()).isNull();
		Long versionBefore = key.getVersion();
		Instant before = Instant.now().minusSeconds(1);
		call(PING, secret).andExpect(status().isOk());
		em.clear();
		ApiKey reloaded = keys.findById(key.getId()).orElseThrow();
		assertThat(reloaded.getLastUsedAt()).isAfterOrEqualTo(before);
		assertThat(reloaded.getVersion()).isEqualTo(versionBefore);
	}

	@Test
	void lastUsedAtIsNotUpdatedOnFailure() throws Exception {
		key.deactivate();
		keys.saveAndFlush(key);
		call(PING, secret).andExpect(status().isUnauthorized());
		em.clear();
		assertThat(keys.findById(key.getId()).orElseThrow().getLastUsedAt()).isNull();
	}

	@Test
	void pathsOutsideMerchantAreNotFiltered() throws Exception {
		call("/api/v1/other/ping", null).andExpect(status().isOk()).andExpect(content().string("no-auth"));
	}

	@Test
	void pathVariantsCannotBypassTheFilter() throws Exception {
		call("/api/v1//merchant/ping", null).andExpect(status().isUnauthorized());
		call("/api/v1/merchant/ping;x=1", null).andExpect(status().isUnauthorized());
		call("/API/V1/MERCHANT/ping", null).andExpect(status().isUnauthorized());
		mvc.perform(get(java.net.URI.create("/api/v1/%6Derchant/ping"))).andExpect(status().isUnauthorized());
		call("/api/v1/merchant/../merchant/ping", null).andExpect(status().isUnauthorized());
	}

	@Test
	void keyLookupUsesTheHashNotTheSecret() {
		assertThat(keys.findByKeyHash(ApiKeySecrets.hash(secret))).isPresent();
		assertThat(keys.findByKeyHash(secret)).isEmpty();
	}
}
