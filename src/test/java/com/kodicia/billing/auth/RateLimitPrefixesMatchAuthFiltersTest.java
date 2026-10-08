package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.login.LoginController;
import com.kodicia.billing.ratelimit.RateLimitFilter;
import com.kodicia.billing.ratelimit.RequestSurfaces;
import com.kodicia.billing.ratelimit.RequestSurfaces.Surface;
import com.kodicia.billing.transactions.payphone.PayphoneGatewayAdapter;
import com.kodicia.billing.transactions.payphone.PayphoneNotificationController;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * Ties the rate limiter's notion of "which surface is this request" to the real authentication filters, so a path
 * spelling that reaches an authentication filter can never land in a different (or no) limiter bucket. Lives in the
 * auth package to read the filters' package-private prefixes and {@code shouldNotFilter}.
 */
class RateLimitPrefixesMatchAuthFiltersTest {

	static final List<String> VARIANTS = List.of(
			// merchant
			"/api/v1/merchant", "/api/v1/merchant/", "/api/v1/merchant/x", "/api/v1/merchant//x", "//api/v1/merchant/x",
			"/api/v1/./merchant/x", "/api/v1/merchant/../merchant/x", "/api/v1/merchant;a=b/x", "/api/v1/%6Derchant/x",
			"/API/V1/MERCHANT/x", "/api/v1/merchantX", "/api/v1/merchan", "/api/v1/merchant%zz", "/api/v1/merchant/%zz",
			// widget
			"/api/v1/checkout", "/api/v1/checkout/", "/api/v1/checkout/session", "/api/v1/checkout//session",
			"/api/v1/%63heckout/session", "/API/V1/CHECKOUT/x", "/api/v1/checkoutX", "/api/v1/checkout/%",
			// admin
			"/api/v1/tenants", "/api/v1/tenants/", "/api/v1/tenants/x", "/api/v1/tenantsX", "/api/v1/TENANTS",
			"/api/v1/gateways", "/api/v1/gateways/x/y", "/api/v1/platform-users", "/api/v1/platform-usersZ",
			"/api/v1/admin", "/api/v1/admin/x", "/api/v1/adminfoo", "//api//v1//admin/x", "/api/v1/./admin",
			"/api/v1/admin;x=1", "/api/v1/%61dmin", "/x/../api/v1/tenants", "/api/v1/tenants%zz",
			// tenant portal
			"/api/v1/tenant", "/api/v1/tenant/", "/api/v1/tenant/me", "/api/v1/tenant//me", "//api/v1/tenant/me",
			"/api/v1/./tenant/me", "/api/v1/auth/../tenant/me", "/api/v1/tenant;a=b/me", "/api/v1/%74enant/me",
			"/API/V1/TENANT/me", "/api/v1/tenantx", "/api/v1/tenant-not", "/api/v1/tenant%zz", "/api/v1/tenant/%zz",
			"/api/v1/tenants/../tenant/me", "/api/v1/tenants/tenant",
			// neither
			"/", "/api", "/api/v1", "/api/v1/auth/platform/login", "/api/v1/webhooks/payphone/K/NotificacionPago",
			"/actuator/health", "/v3/api-docs/merchant", "/scalar", "/api/v2/merchant/x", "/other");

	private static MockHttpServletRequest request(String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
		request.setRequestURI(uri);
		return request;
	}

	@Test
	void thePrefixesAreTheOnesTheFiltersAndControllersReallyUse() throws Exception {
		assertThat(RequestSurfaces.MERCHANT_PREFIX).isEqualTo(ApiKeyAuthenticationFilter.PREFIX);
		assertThat(RequestSurfaces.WIDGET_PREFIX).isEqualTo(CheckoutTokenFilter.PREFIX);
		assertThat(RequestSurfaces.ADMIN_PREFIXES).isEqualTo(PlatformAuthenticationFilter.PROTECTED_PREFIXES);
		assertThat(RateLimitFilter.MAX_SUBJECT_LENGTH).isEqualTo(ApiKeyAuthenticationFilter.MAX_KEY_LENGTH)
				.isEqualTo(CheckoutTokenFilter.MAX_TOKEN_LENGTH);
		assertThat(RequestSurfaces.AUTH_PREFIX)
				.isEqualTo(LoginController.class.getAnnotation(RequestMapping.class).value()[0]);
		java.lang.reflect.Field path = PayphoneNotificationController.class.getDeclaredField("PATH");
		path.setAccessible(true);
		assertThat(RequestSurfaces.WEBHOOKS_PREFIX + "/payphone/{endpointKey}/" + PayphoneGatewayAdapter.NOTIFICATION_PATH_SUFFIX)
				.isEqualTo(path.get(null));
	}

	@Test
	void everySpellingTheMerchantFilterHandlesIsAMerchantRequestForTheLimiterAndViceVersa() {
		ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(null);
		for (String uri : VARIANTS) {
			boolean authFilterHandles = !filter.shouldNotFilter(request(uri));
			Surface surface = RequestSurfaces.classify(request(uri));
			assertThat(surface == Surface.MERCHANT || surface == Surface.MALFORMED).as(uri).isEqualTo(authFilterHandles);
		}
	}

	@Test
	void everySpellingTheWidgetFilterHandlesIsAWidgetRequestForTheLimiterAndViceVersa() {
		CheckoutTokenFilter filter = new CheckoutTokenFilter(null, null, null, Duration.ofMinutes(1));
		for (String uri : VARIANTS) {
			boolean authFilterHandles = !filter.shouldNotFilter(request(uri));
			Surface surface = RequestSurfaces.classify(request(uri));
			assertThat(surface == Surface.WIDGET || surface == Surface.MALFORMED).as(uri).isEqualTo(authFilterHandles);
		}
	}

	@Test
	void everySpellingTheWidgetPreflightFilterHandlesIsAWidgetRequestForTheLimiter() {
		CheckoutCorsPreflightFilter filter = new CheckoutCorsPreflightFilter();
		for (String uri : VARIANTS) {
			MockHttpServletRequest request = request(uri);
			request.setMethod("OPTIONS");
			request.addHeader("Origin", "https://shop.example.com");
			request.addHeader("Access-Control-Request-Method", "POST");
			Surface surface = RequestSurfaces.classify(request);
			if (!filter.shouldNotFilter(request)) {
				assertThat(surface == Surface.WIDGET || surface == Surface.MALFORMED).as(uri).isTrue();
			}
		}
	}

	@Test
	void everySpellingThePlatformFilterProtectsIsAnAdminRequestForTheLimiterAndViceVersa() {
		PlatformAuthenticationFilter filter = new PlatformAuthenticationFilter(null, null);
		for (String uri : VARIANTS) {
			boolean authFilterHandles = !filter.shouldNotFilter(request(uri));
			Surface surface = RequestSurfaces.classify(request(uri));
			// a malformed escape is protected by the platform filter too: the limiter treats it as every surface
			assertThat(surface == Surface.ADMIN || surface == Surface.MALFORMED).as(uri).isEqualTo(authFilterHandles);
		}
	}

	@Test
	void everySpellingTheTenantFilterHandlesIsATenantRequestForTheLimiterAndViceVersa() {
		TenantAuthenticationFilter filter = new TenantAuthenticationFilter(null, null);
		PlatformAuthenticationFilter platform = new PlatformAuthenticationFilter(null, null);
		for (String uri : VARIANTS) {
			boolean authFilterHandles = !filter.shouldNotFilter(request(uri));
			Surface surface = RequestSurfaces.classify(request(uri));
			// a malformed escape is protected by every authentication filter: the limiter treats it as every surface
			assertThat(surface == Surface.TENANT || surface == Surface.MALFORMED).as(uri).isEqualTo(authFilterHandles);
			// the two protected areas are disjoint: no spelling is claimed by both the tenant and the platform filter
			// (a malformed escape is claimed by all of them and answered 401 by the first, the platform one)
			if (surface != Surface.MALFORMED) {
				assertThat(authFilterHandles && !platform.shouldNotFilter(request(uri))).as(uri).isFalse();
			}
		}
	}

	@Test
	void theTenantPrefixIsTheOneTheFilterAndTheControllersReallyUse() {
		assertThat(RequestSurfaces.TENANT_PREFIX).isEqualTo(TenantAuthenticationFilter.PREFIX);
		assertThat(RequestSurfaces.ADMIN_PREFIXES).doesNotContain(TenantAuthenticationFilter.PREFIX);
		assertThat(PlatformAuthenticationFilter.PROTECTED_PREFIXES).noneMatch(
				prefix -> prefix.equals(TenantAuthenticationFilter.PREFIX));
	}

	@Test
	void nothingTheAuthFiltersProtectCanBeClassifiedAsNeverLimited() {
		ApiKeyAuthenticationFilter merchant = new ApiKeyAuthenticationFilter(null);
		CheckoutTokenFilter widget = new CheckoutTokenFilter(null, null, null, Duration.ofMinutes(1));
		PlatformAuthenticationFilter admin = new PlatformAuthenticationFilter(null, null);
		TenantAuthenticationFilter tenant = new TenantAuthenticationFilter(null, null);
		for (String uri : VARIANTS) {
			MockHttpServletRequest request = request(uri);
			boolean protectedPath = !merchant.shouldNotFilter(request) || !widget.shouldNotFilter(request)
					|| !admin.shouldNotFilter(request) || !tenant.shouldNotFilter(request);
			if (protectedPath) {
				assertThat(RequestSurfaces.classify(request)).as(uri).isNotIn(Surface.EXEMPT, Surface.OTHER);
			}
		}
	}
}
