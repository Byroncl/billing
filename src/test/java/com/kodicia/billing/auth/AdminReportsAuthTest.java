package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/** {@code /api/v1/admin/**} is a protected prefix: platform token only, on every method and path. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(AdminTokens.class)
public class AdminReportsAuthTest {

	static final String PREFIX = "/api/v1/admin";
	static final List<String> ENDPOINTS = List.of("/api/v1/admin/reports/summary", "/api/v1/admin/reports/timeseries",
			"/api/v1/admin/reports/by-gateway", "/api/v1/admin/reports/by-tenant", "/api/v1/admin/reports/overview",
			"/api/v1/admin/reports/limits-alerts");

	@Autowired
	MockMvc mvc;
	@Autowired
	AdminTokens admin;
	@Autowired
	PlatformUserRepository users;

	PlatformUser staff;
	String token;

	@BeforeEach
	void seed() {
		staff = users.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		token = admin.tokenFor(staff);
	}

	private static String bearer(String t) {
		return "Bearer " + t;
	}

	private void assertUnauthorized(ResultActions r) throws Exception {
		r.andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"))
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value(PlatformAuthenticationFilter.UNAUTHORIZED));
	}

	@Test
	void theAdminPrefixIsRegisteredInTheSingleProtectedPrefixConstant() {
		assertThat(PlatformAuthenticationFilter.PROTECTED_PREFIXES).contains(PREFIX);
		assertThat(PlatformAuthenticationFilter.PROTECTED_PREFIXES).containsExactly("/api/v1/tenants",
				"/api/v1/gateways", "/api/v1/platform-users", PREFIX);
	}

	@Test
	void aPlatformTokenReachesEveryAdminReport() throws Exception {
		for (String path : ENDPOINTS) {
			mvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk());
		}
	}

	@Test
	void everyReportAndMethodWithoutATokenIs401() throws Exception {
		for (String path : ENDPOINTS) {
			assertUnauthorized(mvc.perform(get(path)));
			assertUnauthorized(mvc.perform(post(path)));
			assertUnauthorized(mvc.perform(put(path)));
			assertUnauthorized(mvc.perform(patch(path)));
			assertUnauthorized(mvc.perform(delete(path)));
			assertThat(mvc.perform(head(path)).andReturn().getResponse().getStatus()).isEqualTo(401);
			assertThat(mvc.perform(options(path)).andReturn().getResponse().getStatus()).isEqualTo(401);
		}
		// Unmapped paths under the prefix are 401 as well, never a revealing 404.
		assertUnauthorized(mvc.perform(get(PREFIX)));
		assertUnauthorized(mvc.perform(get(PREFIX + "/reports")));
		assertUnauthorized(mvc.perform(get(PREFIX + "/anything/deep")));
	}

	@Test
	void aTenantTokenIs403OnEveryReport() throws Exception {
		String tenant = admin.tenantToken();
		for (String path : ENDPOINTS) {
			for (MockHttpServletRequestBuilder req : List.of(get(path), post(path), put(path), patch(path), delete(path))) {
				mvc.perform(req.header("Authorization", bearer(tenant))).andExpect(status().isForbidden())
						.andExpect(jsonPath("$.detail").value(PlatformAuthenticationFilter.FORBIDDEN))
						.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
			}
		}
	}

	@Test
	void anApiKeyIsNotAnAccessCredentialForTheAdminReports() throws Exception {
		for (String path : ENDPOINTS) {
			assertUnauthorized(mvc.perform(get(path).header("X-API-Key", "kod_" + "a".repeat(40))));
			assertUnauthorized(mvc.perform(get(path).header("X-API-Key", token)));
			assertUnauthorized(mvc.perform(get(path).header("Authorization", "Bearer kod_" + "a".repeat(40))));
		}
	}

	@Test
	void malformedOrMisplacedTokensAreAll401() throws Exception {
		for (String path : ENDPOINTS) {
			assertUnauthorized(mvc.perform(get(path).header("Authorization", "Bearer")));
			assertUnauthorized(mvc.perform(get(path).header("Authorization", "Basic " + token)));
			assertUnauthorized(mvc.perform(get(path).header("Authorization", bearer(token) + "x")));
			assertUnauthorized(mvc.perform(get(path).queryParam("access_token", token)));
			assertUnauthorized(mvc.perform(get(path).header("X-Access-Token", token)));
		}
	}

	@Test
	void aDeactivatedBlockedOrDeletedPlatformUserIs401WithAStillValidToken() throws Exception {
		String path = ENDPOINTS.get(0);
		mvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk());
		staff.deactivate();
		users.saveAndFlush(staff);
		assertUnauthorized(mvc.perform(get(path).header("Authorization", bearer(token))));
		staff.activate();
		staff.block();
		users.saveAndFlush(staff);
		assertUnauthorized(mvc.perform(get(path).header("Authorization", bearer(token))));
		staff.unblock();
		users.saveAndFlush(staff);
		mvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk());
		users.delete(staff);
		users.flush();
		assertUnauthorized(mvc.perform(get(path).header("Authorization", bearer(token))));
	}

	@Test
	void aPlatformTokenDoesNotOpenTheMerchantReports() throws Exception {
		mvc.perform(get("/api/v1/merchant/reports/summary").header("Authorization", bearer(token)))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void lookAlikePrefixesAreNotTheAdminAreaButFailClosedWhenTheyStartWithIt() throws Exception {
		// Not mapped anywhere; the filter treats a path that merely begins with the prefix as protected.
		assertUnauthorized(mvc.perform(get("/api/v1/admin-not/reports")));
		assertUnauthorized(mvc.perform(get("/api/v1/admins")));
		assertUnauthorized(mvc.perform(get("/api/v1/administrator")));
	}
}
