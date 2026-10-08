package com.kodicia.billing.ratelimit;

import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.ADMIN;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.AUTH;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.EXEMPT;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.MALFORMED;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.MERCHANT;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.OTHER;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.TENANT;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.WEBHOOKS;
import static com.kodicia.billing.ratelimit.RequestSurfaces.Surface.WIDGET;
import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.ratelimit.RequestSurfaces.Surface;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.web.MockHttpServletRequest;
import java.util.stream.Stream;

/** The classification the limiter uses, spelled out. The auth package has the test that ties it to the real filters. */
class RequestSurfacesTest {

	private static MockHttpServletRequest request(String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
		request.setRequestURI(uri);
		return request;
	}

	static Stream<Arguments> surfaces() {
		return Stream.of(
				// the plain paths
				Arguments.of("/api/v1/auth/platform/login", AUTH), Arguments.of("/api/v1/auth/tenant/login", AUTH),
				Arguments.of("/api/v1/auth", AUTH), Arguments.of("/api/v1/merchant/transactions", MERCHANT),
				Arguments.of("/api/v1/merchant", MERCHANT), Arguments.of("/api/v1/checkout/session", WIDGET),
				Arguments.of("/api/v1/webhooks/payphone/KEY/NotificacionPago", WEBHOOKS),
				Arguments.of("/api/v1/tenants", ADMIN), Arguments.of("/api/v1/tenants/abc/gateways", ADMIN),
				Arguments.of("/api/v1/gateways", ADMIN), Arguments.of("/api/v1/platform-users/x", ADMIN),
				Arguments.of("/api/v1/admin/reports", ADMIN),
				// merchant look-alikes: trailing slash, //, dot segments, ;params, percent-encoding, case
				Arguments.of("/api/v1/merchant/", MERCHANT), Arguments.of("/api/v1/merchant//transactions", MERCHANT),
				Arguments.of("//api//v1//merchant/x", MERCHANT), Arguments.of("/api/v1/./merchant/x", MERCHANT),
				Arguments.of("/api/v1/merchant/../merchant/x", MERCHANT), Arguments.of("/x/../api/v1/merchant/x", MERCHANT),
				Arguments.of("/api/v1/merchant;jsessionid=1/x", MERCHANT), Arguments.of("/api/v1/merchant/x;a=b", MERCHANT),
				Arguments.of("/api/v1/%6Derchant/x", MERCHANT), Arguments.of("/api/v1/merchant%2Fx", MERCHANT),
				Arguments.of("/API/V1/MERCHANT/x", MERCHANT), Arguments.of("/Api/V1/Merchant", MERCHANT),
				// widget look-alikes
				Arguments.of("/api/v1/checkout/", WIDGET), Arguments.of("/api/v1/checkout//session/pay", WIDGET),
				Arguments.of("/api/v1/%63heckout/session", WIDGET), Arguments.of("/API/V1/CHECKOUT/session", WIDGET),
				Arguments.of("/api/v1/checkout;x=1/session", WIDGET), Arguments.of("/api/./v1/checkout/session", WIDGET),
				// login look-alikes
				Arguments.of("/api/v1/auth/", AUTH), Arguments.of("/api/v1//auth/platform/login", AUTH),
				Arguments.of("/api/v1/auth/platform/login/", AUTH), Arguments.of("/api/v1/AUTH/platform/login", AUTH),
				Arguments.of("/api/v1/auth;a=b/platform/login", AUTH), Arguments.of("/api/v1/%61uth/platform/login", AUTH),
				Arguments.of("/api/v1/auth/../auth/platform/login", AUTH),
				// webhooks look-alikes
				Arguments.of("/api/v1/webhooks//payphone/KEY/NotificacionPago", WEBHOOKS),
				Arguments.of("/API/V1/WEBHOOKS/payphone/KEY/x", WEBHOOKS),
				Arguments.of("/api/v1/webhooks/payphone;x/KEY/NotificacionPago", WEBHOOKS),
				// admin: the platform filter protects every spelling that merely BEGINS with a prefix
				Arguments.of("/api/v1/tenantsX", ADMIN), Arguments.of("/api/v1/adminfoo", ADMIN),
				Arguments.of("/api/v1/Tenants/x", ADMIN), Arguments.of("//api/v1/tenants", ADMIN),
				Arguments.of("/api/v1/tenants;a=b", ADMIN), Arguments.of("/api/v1/%74enants", ADMIN),
				Arguments.of("/api/v1/./gateways", ADMIN), Arguments.of("/x/../api/v1/platform-users", ADMIN),
				// tenant portal (T40c): strict segment match like the merchant prefix, NOT a look-alike match like the admin ones
				Arguments.of("/api/v1/tenant", TENANT), Arguments.of("/api/v1/tenant/me", TENANT),
				Arguments.of("/api/v1/tenant/", TENANT), Arguments.of("//api//v1//tenant/x", TENANT),
				Arguments.of("/api/v1/./tenant/x", TENANT), Arguments.of("/api/v1/tenant/../tenant/x", TENANT),
				Arguments.of("/x/../api/v1/tenant/x", TENANT), Arguments.of("/api/v1/tenant;a=b/x", TENANT),
				Arguments.of("/api/v1/tenant/x;a=b", TENANT), Arguments.of("/api/v1/%74enant/x", TENANT),
				Arguments.of("/API/V1/TENANT/x", TENANT), Arguments.of("/api/v1/tenants/../tenant/x", TENANT),
				Arguments.of("/actuator/../api/v1/tenant/x", TENANT), Arguments.of("/scalar/../api/v1/tenant/me", TENANT),
				Arguments.of("/api/v1/tenant%2Fme", TENANT),
				// the admin prefix /api/v1/tenants and the tenant prefix never swallow each other
				Arguments.of("/api/v1/tenants/tenant", ADMIN), Arguments.of("/api/v1/tenants/../tenants/x", ADMIN),
				Arguments.of("/api/v1/tenantx", OTHER), Arguments.of("/api/v1/tenant-not", OTHER),
				Arguments.of("/api/v1/tenan", OTHER), Arguments.of("/api/v1/merchant/tenant", MERCHANT),
				Arguments.of("/api/v1/auth/tenant/login", AUTH),
				// never limited
				Arguments.of("/actuator", EXEMPT), Arguments.of("/actuator/health", EXEMPT),
				Arguments.of("/actuator/health/liveness", EXEMPT), Arguments.of("/actuator/health/readiness", EXEMPT),
				Arguments.of("//actuator//health", EXEMPT), Arguments.of("/actuator/./health", EXEMPT),
				Arguments.of("/v3/api-docs", EXEMPT), Arguments.of("/v3/api-docs/merchant", EXEMPT),
				Arguments.of("/v3/api-docs/swagger-config", EXEMPT), Arguments.of("/scalar", EXEMPT),
				Arguments.of("/scalar/index.html", EXEMPT),
				// bypass attempts: an exempt prefix in front of a protected path is protected
				Arguments.of("/actuator/../api/v1/merchant/x", MERCHANT), Arguments.of("/scalar/../api/v1/auth/platform/login", AUTH),
				Arguments.of("/v3/api-docs/../../api/v1/checkout/session", WIDGET),
				Arguments.of("/actuator/health/../../api/v1/tenants", ADMIN),
				Arguments.of("/actuator%2F..%2Fapi/v1/merchant", MERCHANT),
				// the exempt prefix needs a boundary
				Arguments.of("/actuatorX", OTHER), Arguments.of("/scalarX/health", OTHER),
				Arguments.of("/v3/api-docsX", OTHER),
				// anything else still counts in the coarse bucket
				Arguments.of("/", OTHER), Arguments.of("/anything", OTHER), Arguments.of("/api/v1", OTHER),
				Arguments.of("/api/v1/unknown/x", OTHER), Arguments.of("/api/v2/merchant/x", OTHER),
				Arguments.of("/error", OTHER),
				// a malformed escape is protected by every auth filter, so it is limited like all of them
				Arguments.of("/api/v1/merchant/%zz", MALFORMED), Arguments.of("/api/v1/checkout/%", MALFORMED),
				Arguments.of("/%E0%A4%A", MALFORMED));
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@MethodSource("surfaces")
	void classifiesLikeTheAuthFiltersDo(String uri, Surface expected) {
		assertThat(RequestSurfaces.classify(request(uri))).isEqualTo(expected);
	}

	@Test
	void theContextPathIsIgnored() {
		MockHttpServletRequest request = request("/billing/api/v1/merchant/x");
		request.setContextPath("/billing");

		assertThat(RequestSurfaces.classify(request)).isEqualTo(MERCHANT);
	}

	@Test
	void everyAdminPrefixAndItsSubpathsAreAdmin() {
		for (String prefix : RequestSurfaces.ADMIN_PREFIXES) {
			assertThat(RequestSurfaces.classify(request(prefix))).as(prefix).isEqualTo(ADMIN);
			assertThat(RequestSurfaces.classify(request(prefix + "/x/y"))).as(prefix).isEqualTo(ADMIN);
		}
		assertThat(RequestSurfaces.ADMIN_PREFIXES).containsExactly("/api/v1/tenants", "/api/v1/gateways",
				"/api/v1/platform-users", "/api/v1/admin");
	}

	@Test
	void theTenantPrefixIsOneConstantAndEveryRouteUnderItIsClassifiedExactlyOnce() {
		assertThat(RequestSurfaces.TENANT_PREFIX).isEqualTo("/api/v1/tenant");
		assertThat(RequestSurfaces.ADMIN_PREFIXES).doesNotContain(RequestSurfaces.TENANT_PREFIX);
		for (String path : List.of("", "/", "/me", "/transactions", "/transactions/x/events", "/reports/summary", "/refunds/x",
				"/a/b/c/d", "/a;b=c/d")) {
			assertThat(RequestSurfaces.classify(request(RequestSurfaces.TENANT_PREFIX + path))).as(path).isEqualTo(TENANT);
		}
		// no other prefix of the limiter claims a tenant path, and the tenant prefix claims none of theirs
		for (String other : List.of(RequestSurfaces.AUTH_PREFIX, RequestSurfaces.MERCHANT_PREFIX, RequestSurfaces.WIDGET_PREFIX,
				RequestSurfaces.WEBHOOKS_PREFIX, "/api/v1/tenants", "/api/v1/gateways", "/api/v1/platform-users", "/api/v1/admin")) {
			assertThat(RequestSurfaces.classify(request(other + "/x"))).as(other).isNotEqualTo(TENANT);
			assertThat(RequestSurfaces.classify(request(other))).as(other).isNotEqualTo(TENANT);
		}
	}

	static Stream<Arguments> keys() {
		return Stream.of(Arguments.of("/api/v1/webhooks/payphone/AbC_-123/NotificacionPago", "AbC_-123"),
				Arguments.of("/api/v1/webhooks/payphone/AbC/NotificacionPago", "AbC"),
				Arguments.of("/api/v1/webhooks/payphone/abc/NotificacionPago", "abc"),
				Arguments.of("//api/v1//webhooks//payphone//AbC//NotificacionPago", "AbC"),
				Arguments.of("/API/v1/WEBHOOKS/Payphone/AbC/x", "AbC"),
				Arguments.of("/api/v1/webhooks/payphone;a=b/AbC;c=d/NotificacionPago", "AbC"),
				Arguments.of("/api/v1/webhooks/payphone/%41bC/NotificacionPago", "AbC"),
				Arguments.of("/api/v1/webhooks/./payphone/AbC/NotificacionPago", "AbC"),
				Arguments.of("/api/v1/webhooks/payphone/AbC", "AbC"),
				Arguments.of("/api/v1/webhooks/payphone/", null), Arguments.of("/api/v1/webhooks/payphone", null),
				Arguments.of("/api/v1/webhooks/other/AbC/x", "AbC"), Arguments.of("/api/v1/webhooks", null),
				Arguments.of("/api/v1/merchant/payphone/AbC/x", null), Arguments.of("/api/v1/webhooks/payphone/%zz/x", null),
				Arguments.of("/api/v1/webhooks/payphone/" + "k".repeat(257) + "/x", null));
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@MethodSource("keys")
	void extractsTheEndpointKeyKeepingItsCase(String uri, String expected) {
		assertThat(RequestSurfaces.webhookEndpointKey(request(uri))).isEqualTo(expected);
	}

	@Test
	void theSurfaceNamesAreStable() {
		assertThat(List.of(Surface.values())).extracting(Enum::name).containsExactly("AUTH", "MERCHANT", "WIDGET",
				"WEBHOOKS", "ADMIN", "TENANT", "MALFORMED", "EXEMPT", "OTHER");
	}
}
