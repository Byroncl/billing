package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.login.AuthenticatedPrincipal;
import com.kodicia.billing.login.LoginKind;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.repository.UserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The tenant surface of the limiter inside the real filter chain (same Spring context as the other rate limit tests: the
 * shared base carries the tiny {@code tenant-user} limit, 6 per minute with a burst of 3, and a probe under the tenant
 * prefix).
 */
@org.springframework.transaction.annotation.Transactional
class TenantRateLimitHttpTest extends RateLimitIntegrationTestBase {

	@Autowired
	TenantRepository tenants;
	@Autowired
	UserRepository users;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService tokens;

	private record Login(String bearer) {
	}

	private Login newTenantUser() {
		Tenant tenant = tenants.saveAndFlush(Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
		User user = users.saveAndFlush(User.create(tenant.getId(), "u-" + UUID.randomUUID() + "@acme.test", "HASH", "Ann", "User", null, null));
		return new Login("Bearer " + tokens
				.issue(new AuthenticatedPrincipal(LoginKind.TENANT, user.getPublicId(), tenant.getPublicId())).token());
	}

	private MockHttpServletRequestBuilder tenant(String bearer, String address) {
		return from(get("/api/v1/tenant/rl-ping").header("Authorization", bearer), address);
	}

	private MockHttpServletResponse call(MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request).andReturn().getResponse();
	}

	@Test
	void anAuthenticatedTenantUserIsLimitedPerUserWhateverTheAddressAndAnotherUserIsNot() throws Exception {
		Login alice = newTenantUser();
		Login bob = newTenantUser();

		for (int i = 0; i < 3; i++) {
			assertThat(call(tenant(alice.bearer(), "198.51.100." + (50 + i))).getStatus()).isEqualTo(200);
		}
		MockHttpServletResponse limited = call(tenant(alice.bearer(), "198.51.100.60"));
		assertThat(limited.getStatus()).isEqualTo(429);
		assertThat(limited.getHeader("Retry-After")).isEqualTo("10");
		assertThat(limited.getContentType()).startsWith("application/problem+json");
		assertThat(limited.getContentAsString()).contains("Too many requests. Please retry later.");
		assertThat(call(tenant(bob.bearer(), "198.51.100.50")).getStatus()).isEqualTo(200);

		clock.advance(java.time.Duration.ofSeconds(10));
		assertThat(call(tenant(alice.bearer(), ADDRESS)).getStatus()).isEqualTo(200);
		assertThat(registry.keys()).anyMatch(key -> key.startsWith("tenant-user:"));
		assertThat(registry.keys()).noneMatch(key -> key.startsWith("admin-user:"));
	}

	@Test
	void unauthenticatedAndPlatformAttemptsAreNotChargedToAnyTenantUserAndKeepTheirAnswers() throws Exception {
		PlatformUser staff = platformUsers
				.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		for (int i = 0; i < 6; i++) {
			assertThat(call(from(get("/api/v1/tenant/rl-ping"), ADDRESS)).getStatus()).isEqualTo(401);
			assertThat(call(tenant("Bearer not.a.token", ADDRESS)).getStatus()).isEqualTo(401);
		}
		assertThat(call(tenant("Bearer " + adminTokens.tokenFor(staff), ADDRESS)).getStatus()).isEqualTo(403);
		assertThat(registry.keys()).noneMatch(key -> key.startsWith("tenant-user:"));
	}

	@Test
	void theTenantSurfaceAlsoCountsInTheCoarsePerAddressBucketLikeEverythingElse() throws Exception {
		Login alice = newTenantUser();
		assertThat(call(tenant(alice.bearer(), ADDRESS)).getStatus()).isEqualTo(200);
		assertThat(registry.keys()).anyMatch(key -> key.startsWith("ip:"));
		// the address bucket (burst 50) stops an anonymous flood before any lookup, whatever the token says
		for (int i = 0; i < 60; i++) {
			call(from(get("/api/v1/tenant/rl-ping"), "198.51.100.77"));
		}
		assertThat(call(from(get("/api/v1/tenant/rl-ping"), "198.51.100.77")).getStatus()).isEqualTo(429);
		assertThat(call(tenant(newTenantUser().bearer(), "198.51.100.78")).getStatus()).isEqualTo(200);
	}

	@Test
	void theTenantAndAdminBucketsAreIndependent() throws Exception {
		Login alice = newTenantUser();
		for (int i = 0; i < 4; i++) {
			call(tenant(alice.bearer(), ADDRESS));
		}
		PlatformUser staff = platformUsers
				.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		String admin = "Bearer " + adminTokens.tokenFor(staff);
		assertThat(call(from(get("/api/v1/admin/rl-ping").header("Authorization", admin), ADDRESS)).getStatus()).isEqualTo(200);
	}
}
