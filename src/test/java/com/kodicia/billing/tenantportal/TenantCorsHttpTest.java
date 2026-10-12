package com.kodicia.billing.tenantportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.transactions.TenantPortalTestSupport;
import com.kodicia.billing.users.domain.User;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Per-tenant CORS of the tenant portal (tenant-portal-v1 T3): the tenant's own {@code allowedOrigins} (the same list the
 * checkout widget uses) decide which browser origin may READ the portal answers. A preflight carries no token, so it cannot be
 * tied to a tenant: it is answered for any sane origin and carries no data; the real answer carries the CORS headers only for an
 * origin the authenticated user's tenant allows. Only the portal and the tenant login and refresh endpoints are affected.
 */
public class TenantCorsHttpTest extends TenantPortalTestSupport {

	static final String ALLOWED = "https://portal.acme.example";
	static final String OTHER = "https://evil.example";
	static final String ORIGIN = "Origin";
	static final String ACAO = "Access-Control-Allow-Origin";

	@Autowired
	TenantSettingsRepository settings;

	private void allow(com.kodicia.billing.tenants.domain.Tenant tenant, String... origins) {
		TenantSettings s = settings.findByTenantId(tenant.getId()).orElseGet(() -> TenantSettings.create(tenant.getId()));
		s.replace(null, null, List.of(origins));
		settings.saveAndFlush(s);
	}

	private MockHttpServletRequestBuilder preflight(String path, String origin) {
		return options(path).header(ORIGIN, origin).header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "authorization,content-type,idempotency-key");
	}

	@Test
	void aPreflightOfThePortalNeedsNoTokenAndIsAnsweredForASaneOrigin() throws Exception {
		MvcResult result = http.perform(preflight(PORTAL + "/transactions", ALLOWED)).andExpect(status().isNoContent()).andReturn();

		assertThat(result.getResponse().getHeader(ACAO)).isEqualTo(ALLOWED);
		assertThat(result.getResponse().getHeader("Access-Control-Allow-Methods")).contains("GET").contains("POST");
		assertThat(result.getResponse().getHeader("Access-Control-Allow-Headers")).containsIgnoringCase("Authorization")
				.containsIgnoringCase("Content-Type").containsIgnoringCase("Idempotency-Key");
		assertThat(result.getResponse().getHeader("Access-Control-Max-Age")).isNotBlank();
		assertThat(result.getResponse().getHeaders("Vary")).contains("Origin");
		assertThat(result.getResponse().getContentAsString()).isEmpty();
		// no credentials mode: never "true"
		assertThat(result.getResponse().getHeader("Access-Control-Allow-Credentials")).isNull();
	}

	@Test
	void aPreflightOfAJunkOriginGetsNoCorsHeaders() throws Exception {
		MvcResult result = http.perform(preflight(PORTAL + "/me", "https://bad origin\r\nX: y")).andReturn();
		assertThat(result.getResponse().getHeader(ACAO)).isNull();
		MvcResult result2 = http.perform(preflight(PORTAL + "/me", "null")).andReturn();
		assertThat(result2.getResponse().getHeader(ACAO)).isNull();
	}

	@Test
	void theLoginAndRefreshEndpointsAnswerPreflightsToo() throws Exception {
		for (String path : new String[] { "/api/v1/auth/tenant/login", "/api/v1/auth/tenant/refresh" }) {
			assertThat(http.perform(preflight(path, ALLOWED)).andExpect(status().isNoContent()).andReturn().getResponse()
					.getHeader(ACAO)).isEqualTo(ALLOWED);
		}
	}

	@Test
	void otherAreasKeepTheirOwnCorsBehaviour() throws Exception {
		for (String path : new String[] { "/api/v1/merchant/transactions", "/api/v1/tenants", "/api/v1/auth/platform/login" }) {
			MvcResult result = http.perform(preflight(path, ALLOWED)).andReturn();
			assertThat(result.getResponse().getHeader(ACAO)).as(path).isNull();
		}
	}

	@Test
	void theAnswerCarriesTheHeadersOnlyForAnOriginOfTheUsersTenant() throws Exception {
		Account acme = account();
		allow(acme.tenant(), ALLOWED);
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		String auth = bearerOf(user, acme.tenant());

		MvcResult allowed = http.perform(get(PORTAL + "/me").header("Authorization", auth).header(ORIGIN, ALLOWED))
				.andExpect(status().isOk()).andReturn();
		assertThat(allowed.getResponse().getHeader(ACAO)).isEqualTo(ALLOWED);
		assertThat(allowed.getResponse().getHeaders("Vary")).contains("Origin");
		assertThat(allowed.getResponse().getHeader("Access-Control-Allow-Credentials")).isNull();

		MvcResult other = http.perform(get(PORTAL + "/me").header("Authorization", auth).header(ORIGIN, OTHER))
				.andExpect(status().isOk()).andReturn();
		assertThat(other.getResponse().getHeader(ACAO)).isNull();
		assertThat(other.getResponse().getHeaders("Vary")).contains("Origin");

		MvcResult none = http.perform(get(PORTAL + "/me").header("Authorization", auth)).andExpect(status().isOk()).andReturn();
		assertThat(none.getResponse().getHeader(ACAO)).isNull();
	}

	@Test
	void anotherTenantsOriginIsNotAllowed() throws Exception {
		Account acme = account();
		Account globex = account();
		allow(globex.tenant(), ALLOWED);
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);

		MvcResult result = http.perform(get(PORTAL + "/me").header("Authorization", bearerOf(user, acme.tenant()))
				.header(ORIGIN, ALLOWED)).andExpect(status().isOk()).andReturn();
		assertThat(result.getResponse().getHeader(ACAO)).isNull();
	}

	@Test
	void aRefusalAfterAuthenticationStillCarriesTheHeadersButAnUnauthenticatedOneDoesNot() throws Exception {
		Account acme = account();
		allow(acme.tenant(), ALLOWED);
		User nobody = tenantUser(acme.tenant());

		MvcResult forbidden = http.perform(get(PORTAL + "/transactions").header("Authorization", bearerOf(nobody, acme.tenant()))
				.header(ORIGIN, ALLOWED)).andExpect(status().isForbidden()).andReturn();
		assertThat(forbidden.getResponse().getHeader(ACAO)).isEqualTo(ALLOWED);

		MvcResult unauthorized = http.perform(get(PORTAL + "/me").header(ORIGIN, ALLOWED)).andExpect(status().isUnauthorized())
				.andReturn();
		assertThat(unauthorized.getResponse().getHeader(ACAO)).isNull();
	}

	@Test
	void theTenantLoginAndRefreshAnswersCarryTheHeadersForAnAllowedOrigin() throws Exception {
		Account acme = account();
		allow(acme.tenant(), ALLOWED);
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		String credentials = "{\"email\":\"" + user.getEmail() + "\",\"password\":\"a-long-password-123\"}";

		MvcResult login = http.perform(post("/api/v1/auth/tenant/login").contentType(MediaType.APPLICATION_JSON).content(credentials)
				.header(ORIGIN, ALLOWED)).andExpect(status().isOk()).andReturn();
		assertThat(login.getResponse().getHeader(ACAO)).isEqualTo(ALLOWED);
		MvcResult otherOrigin = http.perform(post("/api/v1/auth/tenant/login").contentType(MediaType.APPLICATION_JSON)
				.content(credentials).header(ORIGIN, OTHER)).andExpect(status().isOk()).andReturn();
		assertThat(otherOrigin.getResponse().getHeader(ACAO)).isNull();

		String refreshToken = new tools.jackson.databind.ObjectMapper().readTree(login.getResponse().getContentAsString())
				.get("refreshToken").asString();
		MvcResult refreshed = http.perform(post("/api/v1/auth/tenant/refresh").contentType(MediaType.APPLICATION_JSON)
				.content("{\"refreshToken\":\"" + refreshToken + "\"}").header(ORIGIN, ALLOWED)).andExpect(status().isOk())
				.andReturn();
		assertThat(refreshed.getResponse().getHeader(ACAO)).isEqualTo(ALLOWED);
	}
}
