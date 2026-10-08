package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.login.LoginKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tenant authentication filter in isolation (no Spring context): what it demands, which paths it claims (and, as
 * important, which it does not), and that it fails closed. The same filter over the real database and real tokens is in
 * {@code transactions.TenantPortalHttpTest}.
 */
class TenantAuthenticationFilterTest {

	static final String UNAUTHORIZED = "Missing or invalid access token.";
	static final String FORBIDDEN = "This endpoint requires a tenant access token.";

	private final UUID userId = UUID.randomUUID();
	private final UUID tenantId = UUID.randomUUID();
	private final TenantPrincipal live = new TenantPrincipal(userId, tenantId, 11L, 22L);
	private final ObjectMapper json = new ObjectMapper();

	private AccessTokenVerifier verifierOf(VerifiedAccessToken token) {
		return raw -> raw.equals("good") ? Optional.of(token) : Optional.empty();
	}

	private TenantAuthenticationFilter filter(AccessTokenVerifier verifier, TenantUserLookup lookup) {
		StaticListableBeanFactory beans = new StaticListableBeanFactory();
		if (verifier != null) {
			beans.addBean("verifier", verifier);
		}
		if (lookup != null) {
			beans.addBean("lookup", lookup);
		}
		return new TenantAuthenticationFilter(beans.getBeanProvider(AccessTokenVerifier.class),
				beans.getBeanProvider(TenantUserLookup.class));
	}

	private TenantAuthenticationFilter validFilter() {
		return filter(verifierOf(new VerifiedAccessToken(LoginKind.TENANT, userId, tenantId)),
				(user, tenant) -> user.equals(userId) && tenant.equals(tenantId) ? Optional.of(live) : Optional.empty());
	}

	private record Outcome(MockHttpServletResponse response, MockFilterChain chain, MockHttpServletRequest request) {
		boolean passed() {
			return chain.getRequest() != null;
		}
	}

	private Outcome run(TenantAuthenticationFilter filter, String method, String uri, String authorization) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
		request.setRequestURI(uri);
		if (authorization != null) {
			request.addHeader("Authorization", authorization);
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(request, response, chain);
		return new Outcome(response, chain, request);
	}

	private void assertUnauthorized(Outcome outcome) throws Exception {
		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(401);
		assertThat(outcome.response().getHeader("WWW-Authenticate")).isEqualTo("Bearer");
		assertThat(outcome.response().getContentType()).startsWith("application/problem+json");
		JsonNode body = json.readTree(outcome.response().getContentAsString());
		assertThat(body.get("detail").asString()).isEqualTo(UNAUTHORIZED);
	}

	// ---------------------------------------------------------------------------------------------- happy path

	@Test
	void aValidLiveTenantTokenPassesAndExposesThePrincipal() throws Exception {
		Outcome outcome = run(validFilter(), "GET", "/api/v1/tenant/me", "Bearer good");

		assertThat(outcome.passed()).isTrue();
		assertThat(outcome.request().getAttribute(TenantContext.ATTRIBUTE)).isEqualTo(live);
		assertThat(outcome.request().getAttribute(PlatformContext.ATTRIBUTE)).isNull();
	}

	@Test
	void theBearerSchemeIsCaseInsensitive() throws Exception {
		assertThat(run(validFilter(), "GET", "/api/v1/tenant/me", "bearer good").passed()).isTrue();
		assertThat(run(validFilter(), "GET", "/api/v1/tenant/me", "BEARER good").passed()).isTrue();
	}

	@Test
	void theContextReadsThePrincipalOfTheCurrentRequestAndFailsOutsideOne() {
		org.assertj.core.api.Assertions.assertThatThrownBy(TenantContext::require).isInstanceOf(IllegalStateException.class);
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tenant/me");
		request.setAttribute(TenantContext.ATTRIBUTE, live);
		org.springframework.web.context.request.RequestContextHolder
				.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
		try {
			assertThat(TenantContext.require()).isEqualTo(live);
		}
		finally {
			org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
		}
	}

	// ---------------------------------------------------------------------------------------------- the one generic 401

	@Test
	void everyKindOfBadCredentialIsTheSameGeneric401() throws Exception {
		List<String> bad = new ArrayList<>(List.of("", " ", "Bearer", "Bearer ", "Bearer  good", "Basic good", "Token good", "good",
				"Bearer goodx", "Bearer good extra", "Bearer " + "a".repeat(5000), "Digest good"));
		String expected = null;
		for (String header : bad) {
			Outcome outcome = run(validFilter(), "GET", "/api/v1/tenant/me", header);
			assertUnauthorized(outcome);
			String body = outcome.response().getContentAsString();
			expected = expected == null ? body : expected;
			assertThat(body).as(header.length() > 30 ? header.substring(0, 30) : header).isEqualTo(expected);
		}
		assertUnauthorized(run(validFilter(), "GET", "/api/v1/tenant/me", null));
	}

	@Test
	void twoAuthorizationHeadersAreRejected() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tenant/me");
		request.addHeader("Authorization", "Bearer good");
		request.addHeader("Authorization", "Bearer good");
		MockHttpServletResponse response = new MockHttpServletResponse();
		validFilter().doFilter(request, response, new MockFilterChain());
		assertThat(response.getStatus()).isEqualTo(401);
	}

	@Test
	void aVerifierThatRefusesOrFailsIsA401NeverAPass() throws Exception {
		TenantUserLookup anyone = (user, tenant) -> Optional.of(live);
		assertUnauthorized(run(filter(raw -> Optional.empty(), anyone), "GET", "/api/v1/tenant/me", "Bearer good"));
		assertUnauthorized(run(filter(raw -> null, anyone), "GET", "/api/v1/tenant/me", "Bearer good"));
		assertUnauthorized(run(filter(raw -> {
			throw new IllegalStateException("boom");
		}, anyone), "GET", "/api/v1/tenant/me", "Bearer good"));
	}

	@Test
	void unknownInactiveOrBlockedUsersAndTenantsAreTheSameGeneric401() throws Exception {
		// the lookup says "not live" for all of them: the filter cannot (and must not) tell them apart
		TenantAuthenticationFilter notLive = filter(verifierOf(new VerifiedAccessToken(LoginKind.TENANT, userId, tenantId)),
				(user, tenant) -> Optional.empty());
		String first = null;
		for (int i = 0; i < 3; i++) {
			Outcome outcome = run(notLive, "GET", "/api/v1/tenant/me", "Bearer good");
			assertUnauthorized(outcome);
			first = first == null ? outcome.response().getContentAsString() : first;
			assertThat(outcome.response().getContentAsString()).isEqualTo(first);
		}
	}

	@Test
	void theTokenOfAUserWhoseTenantDiffersFromTheClaimIsRefusedByTheLookupPairing() throws Exception {
		AtomicInteger asked = new AtomicInteger();
		UUID claimedTenant = UUID.randomUUID();
		TenantAuthenticationFilter filter = filter(verifierOf(new VerifiedAccessToken(LoginKind.TENANT, userId, claimedTenant)),
				(user, tenant) -> {
					asked.incrementAndGet();
					// a real lookup pairs the user with ITS tenant: the claimed one is not it
					return tenant.equals(tenantId) ? Optional.of(live) : Optional.empty();
				});
		assertUnauthorized(run(filter, "GET", "/api/v1/tenant/me", "Bearer good"));
		assertThat(asked).hasValue(1);
	}

	@Test
	void aTenantTokenWithoutATenantClaimIsRefused() throws Exception {
		TenantAuthenticationFilter filter = filter(verifierOf(new VerifiedAccessToken(LoginKind.TENANT, userId, null)),
				(user, tenant) -> Optional.of(live));
		assertUnauthorized(run(filter, "GET", "/api/v1/tenant/me", "Bearer good"));
	}

	// ---------------------------------------------------------------------------------------------- a platform token

	@Test
	void aPlatformTokenIs403WithItsOwnFixedTextAndNeverReachesTheLookup() throws Exception {
		AtomicInteger asked = new AtomicInteger();
		TenantAuthenticationFilter filter = filter(verifierOf(new VerifiedAccessToken(LoginKind.PLATFORM, userId, null)),
				(user, tenant) -> {
					asked.incrementAndGet();
					return Optional.of(live);
				});

		Outcome outcome = run(filter, "GET", "/api/v1/tenant/me", "Bearer good");

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
		assertThat(outcome.response().getContentType()).startsWith("application/problem+json");
		assertThat(json.readTree(outcome.response().getContentAsString()).get("detail").asString()).isEqualTo(FORBIDDEN);
		assertThat(outcome.response().getContentAsString()).doesNotContain("requiredPermission");
		assertThat(asked).hasValue(0);
	}

	// ---------------------------------------------------------------------------------------------- fail closed

	@Test
	void withoutAVerifierOrALookupEveryRequestIsRejected() throws Exception {
		assertUnauthorized(run(filter(null, null), "GET", "/api/v1/tenant/me", "Bearer good"));
		assertUnauthorized(run(filter(verifierOf(new VerifiedAccessToken(LoginKind.TENANT, userId, tenantId)), null), "GET",
				"/api/v1/tenant/me", "Bearer good"));
		assertUnauthorized(run(filter(null, (user, tenant) -> Optional.of(live)), "GET", "/api/v1/tenant/me", "Bearer good"));
	}

	@Test
	void aDatabaseOutageIs503WithRetryAfterNeverA401OrAPass() throws Exception {
		TenantAuthenticationFilter filter = filter(verifierOf(new VerifiedAccessToken(LoginKind.TENANT, userId, tenantId)),
				(user, tenant) -> {
					throw new DataAccessResourceFailureException("jdbc:postgresql://secret-host:5432/billing refused");
				});

		Outcome outcome = run(filter, "GET", "/api/v1/tenant/me", "Bearer good");

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(503);
		assertThat(outcome.response().getHeader("Retry-After")).isEqualTo("5");
		assertThat(outcome.response().getContentAsString()).doesNotContain("secret-host");
		assertThat(json.readTree(outcome.response().getContentAsString()).get("detail").asString())
				.isEqualTo("The service is temporarily unavailable. Please retry.");
	}

	@Test
	void anOutageInsideTheVerifierIs503Too() throws Exception {
		TenantAuthenticationFilter filter = filter(raw -> {
			throw new DataAccessResourceFailureException("connection refused");
		}, (user, tenant) -> Optional.of(live));
		assertThat(run(filter, "GET", "/api/v1/tenant/me", "Bearer good").response().getStatus()).isEqualTo(503);
	}

	@Test
	void anyOtherFailureOfTheLookupIsNotAPass() throws Exception {
		TenantAuthenticationFilter filter = filter(verifierOf(new VerifiedAccessToken(LoginKind.TENANT, userId, tenantId)),
				(user, tenant) -> {
					throw new IllegalStateException("boom");
				});
		org.assertj.core.api.Assertions
				.assertThatThrownBy(() -> run(filter, "GET", "/api/v1/tenant/me", "Bearer good"))
				.isInstanceOf(RuntimeException.class);
	}

	// ---------------------------------------------------------------------------------------------- which paths

	@Test
	void everyMethodIncludingHeadAndOptionsNeedsTheToken() throws Exception {
		for (String method : List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")) {
			assertUnauthorized(run(validFilter(), method, "/api/v1/tenant/transactions", null));
			assertThat(run(validFilter(), method, "/api/v1/tenant/transactions", "Bearer good").passed()).as(method).isTrue();
		}
	}

	@Test
	void thePrefixIsOneConstantInLowerCase() {
		assertThat(TenantAuthenticationFilter.PREFIX).isEqualTo("/api/v1/tenant");
	}

	@Test
	void theTenantPrefixClaimsItsOwnSpellingsAndNotTheAdminTenantsPrefix() throws Exception {
		List<String> claimed = List.of("/api/v1/tenant", "/api/v1/tenant/", "/api/v1/tenant/me", "/api/v1/tenant//me",
				"//api/v1/tenant/me", "/api/v1/./tenant/me", "/api/v1/tenant/./me", "/api/v1/auth/../tenant/me",
				"/api/v1/x/../tenant/me", "/api/v1/tenant;a=b/me", "/api/v1/tenant/me;a=b", "/API/V1/TENANT/me",
				"/api/v1/%74enant/me", "/api/v1/tenant/%6De", "/api/v1/tenants/../tenant/me", "/api/v1/tenant%zz",
				"/api/v1/tenant/%zz");
		for (String uri : claimed) {
			assertUnauthorized(run(validFilter(), "GET", uri, null));
		}
		List<String> notClaimed = List.of("/api/v1/tenants", "/api/v1/tenants/x", "/api/v1/tenants/tenant/x", "/api/v1/tenantsx",
				"/api/v1/tenantx", "/api/v1/tenant-not", "/api/v1/merchant/tenant", "/api/v1/auth/tenant/login", "/api/v1/gateways",
				"/api/v1/admin/tenant", "/api/v1", "/", "/actuator/health", "/v3/api-docs/tenant", "/api/v1/tenants/../merchant/x",
				"/api/v1/TENANTS");
		for (String uri : notClaimed) {
			Outcome outcome = run(validFilter(), "GET", uri, null);
			assertThat(outcome.passed()).as(uri).isTrue();
			assertThat(outcome.request().getAttribute(TenantContext.ATTRIBUTE)).as(uri).isNull();
		}
	}

	@Test
	void theAdminPrefixesAreNotClaimedByTheTenantFilterAndTheTenantPrefixIsNotClaimedByThePlatformFilter() throws Exception {
		PlatformAuthenticationFilter platform = new PlatformAuthenticationFilter(null, null);
		for (String uri : List.of("/api/v1/tenant", "/api/v1/tenant/", "/api/v1/tenant/me", "/api/v1/tenant/transactions/x",
				"/api/v1/Tenant/me", "/api/v1/tenant;a=b/me")) {
			MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
			request.setRequestURI(uri);
			assertThat(platform.shouldNotFilter(request)).as(uri).isTrue();
			assertThat(TenantAuthenticationFilter.appliesTo(request)).as(uri).isTrue();
		}
		for (String prefix : PlatformAuthenticationFilter.PROTECTED_PREFIXES) {
			for (String uri : List.of(prefix, prefix + "/x", prefix + "x", prefix.toUpperCase() + "/x")) {
				MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
				request.setRequestURI(uri);
				assertThat(platform.shouldNotFilter(request)).as(uri).isFalse();
				assertThat(TenantAuthenticationFilter.appliesTo(request)).as(uri).isFalse();
			}
		}
	}

	@Test
	void aMalformedEscapeCountsAsProtectedAndIsNeverServed() throws Exception {
		for (String uri : List.of("/api/v1/tenant%zz", "/api/v1/tenant/%", "/api/v1/%zz/../tenant", "/%zz")) {
			Outcome outcome = run(validFilter(), "GET", uri, null);
			assertThat(outcome.response().getStatus()).as(uri).isEqualTo(401);
			assertThat(outcome.passed()).as(uri + " must not reach the chain").isFalse();
		}
	}

	@Test
	void everyResponseDocumentsTheSameBodyWhateverThePath() throws Exception {
		String expected = run(validFilter(), "GET", "/api/v1/tenant/me", null).response().getContentAsString()
				.replace("/api/v1/tenant/me", "X");
		for (String uri : List.of("/api/v1/tenant/transactions", "/api/v1/tenant", "/api/v1/tenant/reports/summary")) {
			assertThat(run(validFilter(), "GET", uri, null).response().getContentAsString().replace(uri, "X")).isEqualTo(expected);
		}
		assertThat(Map.of("k", expected)).isNotEmpty();
	}
}
