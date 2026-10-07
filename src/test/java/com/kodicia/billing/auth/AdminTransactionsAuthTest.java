package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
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

/** The admin transaction views sit under the protected {@code /api/v1/admin} prefix: platform token only. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(AdminTokens.class)
public class AdminTransactionsAuthTest {

	static final String LIST = "/api/v1/admin/transactions";
	static final String DETAIL = LIST + "/" + UUID.randomUUID();

	@Autowired
	MockMvc mvc;
	@Autowired
	AdminTokens admin;

	private void assertUnauthorized(ResultActions r) throws Exception {
		r.andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"))
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value(PlatformAuthenticationFilter.UNAUTHORIZED));
	}

	@Test
	void aPlatformTokenReachesTheListAndTheDetail() throws Exception {
		String bearer = admin.bearer();
		mvc.perform(get(LIST).header("Authorization", bearer)).andExpect(status().isOk());
		// An unknown id is a 404 from the application (not a 401/403): the request got through.
		mvc.perform(get(DETAIL).header("Authorization", bearer)).andExpect(status().isNotFound());
	}

	@Test
	void withoutATokenEveryMethodIs401() throws Exception {
		for (String path : List.of(LIST, DETAIL)) {
			assertUnauthorized(mvc.perform(get(path)));
			assertUnauthorized(mvc.perform(post(path)));
			assertUnauthorized(mvc.perform(put(path)));
			assertUnauthorized(mvc.perform(patch(path)));
			assertUnauthorized(mvc.perform(delete(path)));
		}
	}

	@Test
	void aTenantTokenIs403() throws Exception {
		String tenant = admin.tenantToken();
		for (String path : List.of(LIST, DETAIL)) {
			for (MockHttpServletRequestBuilder req : List.of(get(path), post(path), delete(path))) {
				mvc.perform(req.header("Authorization", "Bearer " + tenant)).andExpect(status().isForbidden())
						.andExpect(jsonPath("$.detail").value(PlatformAuthenticationFilter.FORBIDDEN))
						.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
			}
		}
	}

	@Test
	void anApiKeyOrAMalformedTokenIsNotAnAdminCredential() throws Exception {
		for (String path : List.of(LIST, DETAIL)) {
			assertUnauthorized(mvc.perform(get(path).header("X-API-Key", "kod_" + "a".repeat(40))));
			assertUnauthorized(mvc.perform(get(path).header("Authorization", "Bearer kod_" + "a".repeat(40))));
			assertUnauthorized(mvc.perform(get(path).header("Authorization", "Bearer")));
			assertUnauthorized(mvc.perform(get(path).queryParam("access_token", admin.token())));
		}
	}

	@Test
	void lookAlikePrefixesFailClosed() throws Exception {
		assertUnauthorized(mvc.perform(get("/api/v1/admin-not/transactions")));
		assertUnauthorized(mvc.perform(get("/api/v1/administrator/transactions/" + UUID.randomUUID())));
		assertUnauthorized(mvc.perform(get("/api/v1/admins/transactions")));
		assertThat(PlatformAuthenticationFilter.PROTECTED_PREFIXES).contains("/api/v1/admin");
	}

	@Test
	void aPlatformTokenDoesNotOpenTheMerchantTimeline() throws Exception {
		mvc.perform(get("/api/v1/merchant/transactions/" + UUID.randomUUID() + "/events").header("Authorization",
				admin.bearer())).andExpect(status().isUnauthorized());
	}
}
