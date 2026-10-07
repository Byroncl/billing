package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.login.TestJwts;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * The platform protection filter over the real stack: every admin prefix needs a valid, live platform token, every
 * path-normalization bypass is closed, tenant tokens are refused with 403, and deactivation takes effect at once.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(AdminTokens.class)
class PlatformAuthenticationFilterTest {

	static final String UNAUTHORIZED = "Missing or invalid access token.";
	static final String FORBIDDEN = "This endpoint requires a platform access token.";
	static final List<String> ADMIN_PREFIXES = List.of("/api/v1/tenants", "/api/v1/gateways", "/api/v1/platform-users",
			"/api/v1/admin");

	@Autowired
	MockMvc mvc;
	@Autowired
	AdminTokens admin;
	@Autowired
	PlatformUserRepository users;
	@Value("${kodicia.auth.jwt-secret}")
	String secretBase64;

	PlatformUser staff;
	String token;

	@BeforeEach
	void seed() {
		staff = users.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		token = admin.tokenFor(staff);
	}

	private static String bearer(String token) {
		return "Bearer " + token;
	}

	/** Same request, but with the raw URI forced (MockMvc would otherwise re-encode or reject odd shapes). */
	private static MockHttpServletRequestBuilder withRawUri(MockHttpServletRequestBuilder builder, String rawUri) {
		return builder.with(request -> {
			request.setRequestURI(rawUri);
			return request;
		});
	}

	private void assertUnauthorized(ResultActions r) throws Exception {
		r.andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"))
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(401)).andExpect(jsonPath("$.detail").value(UNAUTHORIZED));
	}

	private String body(ResultActions r) throws Exception {
		return r.andReturn().getResponse().getContentAsString();
	}

	// ---------------- constant ----------------

	@Test
	void protectedPrefixesAreOneConstantWithTheAdminPrefixes() {
		assertThat(PlatformAuthenticationFilter.PROTECTED_PREFIXES).containsExactlyElementsOf(ADMIN_PREFIXES);
		assertThat(PlatformAuthenticationFilter.PROTECTED_PREFIXES).allMatch(p -> p.equals(p.toLowerCase()));
	}

	// ---------------- happy path ----------------

	@Test
	void validPlatformTokenReachesEveryAdminPrefix() throws Exception {
		mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token))).andExpect(status().isOk());
		mvc.perform(get("/api/v1/gateways").header("Authorization", bearer(token))).andExpect(status().isOk());
		mvc.perform(get("/api/v1/platform-users").header("Authorization", bearer(token))).andExpect(status().isOk());
	}

	@Test
	void theBearerSchemeIsCaseInsensitive() throws Exception {
		mvc.perform(get("/api/v1/tenants").header("Authorization", "bearer " + token)).andExpect(status().isOk());
		mvc.perform(get("/api/v1/tenants").header("Authorization", "BEARER " + token)).andExpect(status().isOk());
	}

	@Test
	void headAndOptionsFollowTheSameRules() throws Exception {
		mvc.perform(head("/api/v1/tenants").header("Authorization", bearer(token)))
				.andExpect(status().isOk());
		assertThat(mvc.perform(head("/api/v1/tenants")).andReturn().getResponse().getStatus()).isEqualTo(401);
		assertThat(mvc.perform(options("/api/v1/tenants")).andReturn().getResponse().getStatus()).isEqualTo(401);
		assertThat(mvc.perform(options("/api/v1/tenants").header("Origin", "https://evil.example.net")
				.header("Access-Control-Request-Method", "GET")).andReturn().getResponse().getStatus())
				.isEqualTo(401);
	}

	// ---------------- missing / malformed credentials ----------------

	@Test
	void everyPrefixAndMethodWithoutATokenIs401() throws Exception {
		for (String prefix : ADMIN_PREFIXES) {
			for (String path : List.of(prefix, prefix + "/" + UUID.randomUUID(), prefix + "/anything/deep")) {
				assertUnauthorized(mvc.perform(get(path)));
				assertUnauthorized(mvc.perform(post(path)));
				assertUnauthorized(mvc.perform(put(path)));
				assertUnauthorized(mvc.perform(patch(path)));
				assertUnauthorized(mvc.perform(delete(path)));
			}
		}
	}

	@Test
	void malformedAuthorizationHeadersAreAll401WithTheSameBody() throws Exception {
		String expected = body(mvc.perform(get("/api/v1/tenants")));
		List<String> headers = new ArrayList<>(List.of("", " ", "Bearer", "Bearer ", "Bearer  " + token,
				"Basic " + token, "Token " + token, token, "Bearer " + token + "x", "Bearer " + token + " extra",
				"Bearer null", "Bearer undefined", "Bearer " + "a".repeat(5000), "Digest " + token));
		for (String h : headers) {
			ResultActions r = mvc.perform(get("/api/v1/tenants").header("Authorization", h));
			assertUnauthorized(r);
			assertThat(body(r)).as("header=" + (h.length() > 40 ? h.substring(0, 40) : h)).isEqualTo(expected);
		}
	}

	@Test
	void twoAuthorizationHeadersAreRejected() throws Exception {
		assertUnauthorized(mvc.perform(
				get("/api/v1/tenants").header("Authorization", bearer(token)).header("Authorization", bearer(token))));
	}

	@Test
	void theTokenIsReadOnlyFromTheAuthorizationHeader() throws Exception {
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").queryParam("access_token", token)));
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").queryParam("token", token)));
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").header("X-API-Key", token)));
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").header("X-Access-Token", token)));
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").header("X-Checkout-Token", token)));
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").cookie(new jakarta.servlet.http.Cookie("token", token))));
	}

	@Test
	void invalidExpiredAndForgedTokensAreAll401WithTheSameBody() throws Exception {
		byte[] key = TestJwts.TEST_SECRET;
		Instant now = Instant.now();
		Map<String, Object> claims = TestJwts.platformClaims(staff.getPublicId(), now);
		Map<String, Object> expired = TestJwts.platformClaims(staff.getPublicId(), now.minusSeconds(7200));
		Map<String, Object> wrongIssuer = TestJwts.platformClaims(staff.getPublicId(), now);
		wrongIssuer.put("iss", "evil");
		Map<String, Object> wrongKind = TestJwts.platformClaims(staff.getPublicId(), now);
		wrongKind.put("kind", "superuser");
		Map<String, Object> unknownSubject = TestJwts.platformClaims(UUID.randomUUID(), now);

		List<String> tokens = List.of(TestJwts.hs256(expired, key), TestJwts.hs256(claims, TestJwts.OTHER_SECRET),
				TestJwts.hs256(wrongIssuer, key), TestJwts.hs256(wrongKind, key),
				TestJwts.unsecured("none", claims), TestJwts.signed("HS512", claims, key),
				TestJwts.forge(TestJwts.header("RS256"), claims, key), TestJwts.hs256(unknownSubject, key),
				TestJwts.withPayload(token, TestJwts.platformClaims(UUID.randomUUID(), now)), "x.y.z", "garbage");

		String expected = body(mvc.perform(get("/api/v1/tenants")));
		for (String t : tokens) {
			ResultActions r = mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(t)));
			assertUnauthorized(r);
			assertThat(body(r)).isEqualTo(expected);
			assertThat(body(r)).doesNotContain(t);
		}
		// Sanity: the very same claims signed correctly are accepted, so each rejection above had one cause.
		mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(TestJwts.hs256(claims, key))))
				.andExpect(status().isOk());
	}

	// ---------------- tenant tokens ----------------

	@Test
	void aValidTenantTokenIs403OnEveryAdminPrefix() throws Exception {
		String tenant = admin.tenantToken();
		for (String prefix : ADMIN_PREFIXES) {
			for (String path : List.of(prefix, prefix + "/" + UUID.randomUUID())) {
				for (MockHttpServletRequestBuilder req : List.of(get(path), post(path), put(path), patch(path),
						delete(path))) {
					mvc.perform(req.header("Authorization", bearer(tenant))).andExpect(status().isForbidden())
							.andExpect(jsonPath("$.status").value(403)).andExpect(jsonPath("$.detail").value(FORBIDDEN))
							.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
				}
			}
		}
	}

	@Test
	void aTenantTokenMintedWithAPlatformUsersIdIsStill403() throws Exception {
		Map<String, Object> claims = TestJwts.tenantClaims(staff.getPublicId(), UUID.randomUUID(), Instant.now());
		mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(TestJwts.hs256(claims, TestJwts.TEST_SECRET))))
				.andExpect(status().isForbidden());
	}

	// ---------------- immediate deactivation ----------------

	@Test
	void deactivatedBlockedOrDeletedPlatformUserIsRejectedWithAStillValidToken() throws Exception {
		String expected = body(mvc.perform(get("/api/v1/tenants")));
		mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token))).andExpect(status().isOk());

		staff.deactivate();
		users.saveAndFlush(staff);
		ResultActions deactivated = mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token)));
		assertUnauthorized(deactivated);
		assertThat(body(deactivated)).isEqualTo(expected);

		staff.activate();
		users.saveAndFlush(staff);
		mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token))).andExpect(status().isOk());

		staff.block();
		users.saveAndFlush(staff);
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token))));

		staff.unblock();
		users.saveAndFlush(staff);
		mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token))).andExpect(status().isOk());

		users.delete(staff);
		users.flush();
		assertUnauthorized(mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token))));
	}

	// ---------------- path bypass variants ----------------

	@Test
	void everyPathNormalizationVariantOfAnAdminPathIs401WithoutAToken() throws Exception {
		List<String> variants = new ArrayList<>();
		for (String p : ADMIN_PREFIXES) {
			String name = p.substring("/api/v1/".length());
			variants.addAll(List.of(p + "/", p + "//", p + "//x", "/" + p, "//" + p.substring(1), "/api/v1//" + name,
					"/api//v1/" + name, "/api/v1/./" + name, "/api/v1/" + name + "/.", "/api/v1/" + name + "/./x",
					"/api/v1/auth/../" + name, "/api/v1/merchant/../" + name, "/api/v1/checkout/../" + name,
					"/api/v1/x/../" + name, "/api/v1/x/y/../../" + name, "/api/v1/" + name + "/x/..",
					"/api/v1/" + name + "/x/../y", p + ";", p + ";a=b", p + ";a=b/x", p + "/;a=b", p + "/x;a=b",
					"/api/v1/auth/..;/" + name, "/api/v1/auth;x=/../" + name, "/api/v1;x=y/" + name,
					p.toUpperCase(), "/Api/V1/" + capitalize(name), "/api/v1/" + name.toUpperCase(),
					p + "/X", "/API/v1/" + name, "/api/V1/" + name,
					"/api/v1/%" + hex(name.charAt(0)) + name.substring(1), "/api/v1/" + name.replace("-", "%2d"),
					"/api/v1/" + name.replace("e", "%65"), "/api/v1/" + name.replace("e", "%45"),
					"/api%2fv1/" + name, "/api/v1%2f" + name, "%2fapi/v1/" + name, "/api/v1/%2e/" + name,
					"/api/v1/auth/%2e%2e/" + name, "/api/v1/auth/%2E%2E/" + name, "/api/v1/auth/.%2e/" + name,
					"/../api/v1/" + name, "/api/../../api/v1/" + name, "/api/v1/auth/%2e%2e%2f" + name, p + "%2f", p + "%2fx", p + "%3bx",
					"/api/v1/auth/..%2f" + name,
					p + "%00", p + "%0a", p + "%20", p + "/%20", "/api/v1/%20/../" + name, p + "?x=1",
					"/api/v1/" + name + "%252fx"));
		}
		for (String variant : variants) {
			for (String method : List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")) {
				int code = mvc.perform(withRawUri(request(HttpMethod.valueOf(method), "/x"), variant)).andReturn()
						.getResponse().getStatus();
				assertThat(code).as(method + " " + variant).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
			}
		}
	}

	private static String capitalize(String s) {
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}

	private static String hex(char c) {
		return Integer.toHexString(c);
	}

	@Test
	void theBypassVariantsGetTheSameFixedProblemBody() throws Exception {
		String expected = body(mvc.perform(get("/api/v1/tenants")));
		for (String variant : List.of("//api/v1/tenants", "/api/v1/tenants/", "/api/v1/auth/../tenants",
				"/API/V1/TENANTS", "/api/v1/tenants;x=y", "/api/v1/%74enants")) {
			ResultActions r = mvc.perform(withRawUri(get("/x"), variant));
			assertUnauthorized(r);
			assertThat(body(r)).isEqualTo(expected.replace("/api/v1/tenants", variant));
		}
	}

	@Test
	void withAValidTokenTheNormalizedFormsStillReachTheController() throws Exception {
		// Past the filter: the trailing-slash form is simply not mapped by Spring MVC (404), not refused (401/403).
		mvc.perform(get("/api/v1/tenants/").header("Authorization", bearer(token))).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/tenants").header("Authorization", bearer(token))).andExpect(status().isOk());
	}

	// ---------------- not protected ----------------

	@Test
	void authMerchantCheckoutDocsAndActuatorAreNotDemandingAPlatformToken() throws Exception {
		// Login endpoints are reachable without a token (validation error, not 401 from the platform filter).
		mvc.perform(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest());
		mvc.perform(post("/api/v1/auth/tenant/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest());

		// Merchant and checkout keep their OWN authentication (their own 401 text, not the platform one).
		mvc.perform(get("/api/v1/merchant/transactions")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value(ApiKeyAuthenticationFilter.DETAIL));
		mvc.perform(get("/api/v1/checkout/session")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value(CheckoutTokenFilter.UNAUTHORIZED));

		// Docs are governed only by DOCS_ENABLED.
		mvc.perform(get("/v3/api-docs/admin")).andExpect(status().isOk());
		mvc.perform(get("/v3/api-docs/auth")).andExpect(status().isOk());
		mvc.perform(get("/scalar")).andExpect(status().isOk());
		int actuator = mvc.perform(get("/actuator/health")).andReturn().getResponse().getStatus();
		assertThat(actuator).isNotIn(401, 403);
	}

	@Test
	void aPlatformTokenDoesNotAuthenticateTheMerchantOrCheckoutApis() throws Exception {
		mvc.perform(get("/api/v1/merchant/transactions").header("Authorization", bearer(token)))
				.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.detail").value(ApiKeyAuthenticationFilter.DETAIL));
		mvc.perform(get("/api/v1/merchant/transactions").header("X-API-Key", token))
				.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/checkout/session").header("Authorization", bearer(token)))
				.andExpect(status().isUnauthorized());
	}

	// ---------------- fail closed wiring ----------------

	private MockHttpServletResponse run(PlatformAuthenticationFilter filter, String authorization) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tenants");
		request.addHeader("Authorization", authorization);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(request, response, chain);
		return response;
	}

	/**
	 * MockMvc itself chokes on malformed escapes (a real container answers 400 before any filter), so the filter is
	 * driven directly: it must treat them as protected, never as "not an admin path".
	 */
	@Test
	void malformedPercentEscapesCountAsProtected() throws Exception {
		StaticListableBeanFactory none = new StaticListableBeanFactory();
		PlatformAuthenticationFilter filter = new PlatformAuthenticationFilter(
				none.getBeanProvider(AccessTokenVerifier.class), none.getBeanProvider(PlatformUserLookup.class));
		for (String uri : List.of("/api/v1/tenants%zz", "/api/v1/tenants%", "/api/v1/gateways%2",
				"/api/v1/%zz/../platform-users", "/%zz", "/api/v1/merchant/%zz")) {
			MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
			request.setRequestURI(uri);
			MockHttpServletResponse response = new MockHttpServletResponse();
			MockFilterChain chain = new MockFilterChain();
			filter.doFilter(request, response, chain);
			assertThat(response.getStatus()).as(uri).isEqualTo(401);
			assertThat(chain.getRequest()).as(uri + " must not reach the chain").isNull();
		}
	}

	@Test
	void pathsOutsideTheAdminPrefixesPassThroughTheFilterUntouched() throws Exception {
		StaticListableBeanFactory none = new StaticListableBeanFactory();
		PlatformAuthenticationFilter filter = new PlatformAuthenticationFilter(
				none.getBeanProvider(AccessTokenVerifier.class), none.getBeanProvider(PlatformUserLookup.class));
		for (String uri : List.of("/api/v1/auth/platform/login", "/api/v1/merchant/transactions",
				"/api/v1/checkout/session", "/v3/api-docs/admin", "/scalar", "/actuator/health", "/",
				"/api/v1/tenants-not", "/api/v1", "/api/v1/auth/../merchant/x")) {
			MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
			request.setRequestURI(uri);
			MockHttpServletResponse response = new MockHttpServletResponse();
			MockFilterChain chain = new MockFilterChain();
			filter.doFilter(request, response, chain);
			boolean prefixLookAlike = uri.equals("/api/v1/tenants-not"); // fail closed: begins with a protected prefix
			assertThat(chain.getRequest() != null).as(uri).isEqualTo(!prefixLookAlike);
		}
	}

	@Test
	void withoutAVerifierOrAUserLookupEveryRequestIsRejected() throws Exception {
		StaticListableBeanFactory none = new StaticListableBeanFactory();
		PlatformAuthenticationFilter noBeans = new PlatformAuthenticationFilter(
				none.getBeanProvider(AccessTokenVerifier.class), none.getBeanProvider(PlatformUserLookup.class));
		assertThat(run(noBeans, "Bearer " + token).getStatus()).isEqualTo(401);

		AccessTokenVerifier alwaysValid = t -> Optional
				.of(new VerifiedAccessToken(com.kodicia.billing.login.LoginKind.PLATFORM, staff.getPublicId(), null));
		StaticListableBeanFactory onlyVerifier = new StaticListableBeanFactory(Map.of("v", alwaysValid));
		PlatformAuthenticationFilter noLookup = new PlatformAuthenticationFilter(
				onlyVerifier.getBeanProvider(AccessTokenVerifier.class),
				onlyVerifier.getBeanProvider(PlatformUserLookup.class));
		assertThat(run(noLookup, "Bearer anything").getStatus()).isEqualTo(401);
	}
}
