package com.kodicia.billing.tenantportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.TenantPortalTestSupport;
import com.kodicia.billing.users.domain.User;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tenant portal refresh token (tenant-portal-v1 T3) end to end: it is only issued to tenant users, it is a different kind of
 * token from the access token (neither is accepted where the other belongs), a refresh re-checks the user AND its tenant, a
 * password change revokes it, and every failure is the same generic 401. Same Spring context as every other
 * {@code TransactionsTestSupport}; the PostgreSQL group runs it again through {@code PgTenantRefreshHttpTest}.
 */
public class TenantRefreshHttpTest extends TenantPortalTestSupport {

	static final String PASSWORD = "a-long-password-123";
	static final String INVALID = "Invalid refresh token.";

	@org.springframework.beans.factory.annotation.Autowired
	jakarta.persistence.EntityManager entityManager;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode body(ResultActions actions) throws Exception {
		return json.readTree(actions.andReturn().getResponse().getContentAsString());
	}

	private ResultActions login(User user) throws Exception {
		return http.perform(post("/api/v1/auth/tenant/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"));
	}

	private ResultActions refresh(String token) throws Exception {
		return http.perform(post("/api/v1/auth/tenant/refresh").contentType(MediaType.APPLICATION_JSON)
				.content("{\"refreshToken\":\"" + token + "\"}"));
	}

	private ResultActions me(String accessToken) throws Exception {
		return http.perform(get(PORTAL + "/me").header("Authorization", "Bearer " + accessToken));
	}

	private JsonNode loggedIn(User user) throws Exception {
		return body(login(user).andExpect(status().isOk()));
	}

	@Test
	void aTenantLoginAlsoReturnsARefreshTokenAndAPlatformLoginDoesNot() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);

		ResultActions result = login(user).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.tokenType").value("Bearer")).andExpect(jsonPath("$.refreshToken").isNotEmpty())
				.andExpect(jsonPath("$.refreshExpiresIn").isNumber());
		JsonNode node = body(result);
		assertThat(node.get("refreshExpiresIn").asLong()).isGreaterThan(node.get("expiresIn").asLong());
		assertThat(node.get("refreshToken").asString()).isNotEqualTo(node.get("accessToken").asString());

		// the platform login keeps its exact shape
		com.kodicia.billing.platform.domain.PlatformUser staff = platformUserRepository.saveAndFlush(
				com.kodicia.billing.platform.domain.PlatformUser.create("rt-" + UUID.randomUUID() + "@kodicia.com",
						passwordEncoder.encode(PASSWORD), "Pla", "Tform"));
		JsonNode platformLogin = body(http.perform(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + staff.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isOk()));
		assertThat(platformLogin.has("refreshToken")).isFalse();
		assertThat(platformLogin.has("refreshExpiresIn")).isFalse();
	}

	@Test
	void aRefreshGivesANewWorkingAccessTokenAndANewRefreshToken() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		JsonNode first = loggedIn(user);

		JsonNode second = body(refresh(first.get("refreshToken").asString()).andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.tokenType").value("Bearer"))
				.andExpect(jsonPath("$.kind").value("tenant")).andExpect(jsonPath("$.subject").value(user.getPublicId().toString())));

		assertThat(second.get("accessToken").asString()).isNotEqualTo(first.get("accessToken").asString());
		assertThat(second.get("refreshToken").asString()).isNotEqualTo(first.get("refreshToken").asString());
		me(second.get("accessToken").asString()).andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(user.getPublicId().toString()));
		// the rotated refresh token refreshes again
		refresh(second.get("refreshToken").asString()).andExpect(status().isOk());
	}

	@Test
	void anAccessTokenIsNotARefreshTokenAndARefreshTokenIsNotAnAccessToken() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		JsonNode tokens = loggedIn(user);

		refresh(tokens.get("accessToken").asString()).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value(INVALID));
		me(tokens.get("refreshToken").asString()).andExpect(status().isUnauthorized());
		http.perform(get(PORTAL + "/transactions").header("Authorization", "Bearer " + tokens.get("refreshToken").asString()))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void garbageMissingAndForgedRefreshTokensAreTheSameGeneric401() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		String good = loggedIn(user).get("refreshToken").asString();
		String tampered = good.substring(0, good.length() - 3) + (good.endsWith("AAA") ? "BBB" : "AAA");

		for (String bad : new String[] { "", "not-a-jwt", "a.b.c", tampered }) {
			refresh(bad).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.detail").value(INVALID));
		}
		http.perform(post("/api/v1/auth/tenant/refresh").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest());
		http.perform(post("/api/v1/auth/tenant/refresh").contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":null}"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void deactivatingOrBlockingTheUserOrItsTenantStopsTheRefresh() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		String refresh = loggedIn(user).get("refreshToken").asString();
		refresh(refresh).andExpect(status().isOk());

		sql.update("update users set is_active = false where id = ?", user.getId());
		refresh(refresh).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.detail").value(INVALID));
		sql.update("update users set is_active = true, is_blocked = true where id = ?", user.getId());
		refresh(refresh).andExpect(status().isUnauthorized());
		sql.update("update users set is_blocked = false where id = ?", user.getId());
		refresh(refresh).andExpect(status().isOk());

		Tenant tenant = acme.tenant();
		sql.update("update tenants set is_blocked = true where id = ?", tenant.getId());
		refresh(refresh).andExpect(status().isUnauthorized());
		sql.update("update tenants set is_blocked = false, is_active = false where id = ?", tenant.getId());
		refresh(refresh).andExpect(status().isUnauthorized());
		sql.update("update tenants set is_active = true where id = ?", tenant.getId());
		refresh(refresh).andExpect(status().isOk());
	}

	@Test
	void aPasswordChangeRevokesEveryRefreshTokenOfTheUser() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		String refresh = loggedIn(user).get("refreshToken").asString();

		sql.update("update users set password_hash = ? where id = ?", passwordEncoder.encode("another-long-password-456"),
				user.getId());
		entityManager.clear(); // the raw SQL bypassed the persistence context of this test transaction

		refresh(refresh).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.detail").value(INVALID));
	}

	@Test
	void aRoleChangeAppliesToTheNewAccessTokenBecausePermissionsAreReadOnEveryRequest() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER);
		JsonNode tokens = loggedIn(user);
		roleAssignments.unassignTenantUserRole(user.getId(), SystemRoles.TENANT_OWNER);

		JsonNode renewed = body(refresh(tokens.get("refreshToken").asString()).andExpect(status().isOk()));

		me(renewed.get("accessToken").asString()).andExpect(status().isOk()).andExpect(jsonPath("$.permissions").isEmpty());
		http.perform(get(PORTAL + "/transactions").header("Authorization", "Bearer " + renewed.get("accessToken").asString()))
				.andExpect(status().isForbidden());
	}

	@Test
	void aRefreshTokenOfAnotherUserNeverYieldsThisUsersAccess() throws Exception {
		Account acme = account();
		User a = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		User b = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		JsonNode renewed = body(refresh(loggedIn(a).get("refreshToken").asString()).andExpect(status().isOk()));
		assertThat(renewed.get("subject").asString()).isEqualTo(a.getPublicId().toString()).isNotEqualTo(b.getPublicId().toString());
	}
}
