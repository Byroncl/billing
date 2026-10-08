package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.auth.PlatformPrincipal;
import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tenant permission filter in isolation (no Spring context): the same rules as the platform one for every kind of
 * handler resolution and failure, plus the explicit "authenticated only" marker. The real stack, the statement count and
 * the real database are in {@link TenantPermissionEnforcementHttpTest}.
 */
@ExtendWith(OutputCaptureExtension.class)
class TenantPermissionEnforcementFilterTest {

	static class Fixtures {
		@RequiresPermission("transactions:read")
		@GetMapping("/api/v1/tenant/transactions")
		public void annotated() {
		}

		@AuthenticatedOnly
		@GetMapping("/api/v1/tenant/me")
		public void authenticatedOnly() {
		}

		@GetMapping("/api/v1/tenant/forgotten")
		public void unannotated() {
		}

		@AuthenticatedOnly
		@RequiresPermission("reports:read")
		@GetMapping("/api/v1/tenant/both")
		public void both() {
		}
	}

	private static final String DENIED = "The required permission is missing.";
	private final ObjectMapper json = new ObjectMapper();
	private final TenantPrincipal principal = new TenantPrincipal(UUID.randomUUID(), UUID.randomUUID(), 77L, 5L);

	private RequestMappingHandlerMapping mapping;
	private EffectivePermissionService permissions;
	private TenantPermissionEnforcementFilter filter;

	@BeforeEach
	void setUp() {
		mapping = mock(RequestMappingHandlerMapping.class);
		permissions = mock(EffectivePermissionService.class);
		filter = new TenantPermissionEnforcementFilter(() -> mapping, () -> permissions);
	}

	private HandlerMethod fixture(String name) throws Exception {
		return new HandlerMethod(new Fixtures(), Fixtures.class.getMethod(name));
	}

	private void resolves(Object handler) throws Exception {
		when(mapping.getHandler(any())).thenReturn(new HandlerExecutionChain(handler));
	}

	private MockHttpServletRequest authenticated(String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
		request.setAttribute(TenantContext.ATTRIBUTE, principal);
		return request;
	}

	private record Outcome(MockHttpServletResponse response, MockFilterChain chain) {
		boolean passed() {
			return chain.getRequest() != null;
		}
	}

	private Outcome run(TenantPermissionEnforcementFilter target, MockHttpServletRequest request) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		target.doFilter(request, response, chain);
		return new Outcome(response, chain);
	}

	private Outcome run(MockHttpServletRequest request) throws Exception {
		return run(filter, request);
	}

	private JsonNode body(Outcome outcome) throws Exception {
		return json.readTree(outcome.response().getContentAsString());
	}

	@Test
	void aMissingPermissionIs403WithTheShapeOfTheAdminBody() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfTenantUser(77L)).thenReturn(Set.of("reports:read"));

		Outcome outcome = run(authenticated("/api/v1/tenant/transactions"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
		assertThat(outcome.response().getContentType()).startsWith("application/problem+json");
		JsonNode body = body(outcome);
		assertThat(body.get("detail").asString()).isEqualTo(DENIED);
		assertThat(body.get("requiredPermission").asString()).isEqualTo("transactions:read");
		assertThat(body.get("title").asString()).isEqualTo("Forbidden");
		assertThat(body.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance",
				"requiredPermission");
		assertThat(outcome.response().getContentAsString()).doesNotContain(principal.publicId().toString())
				.doesNotContain("reports:read");
	}

	@Test
	void aHeldPermissionLetsTheRequestThrough() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfTenantUser(77L)).thenReturn(Set.of("transactions:read"));

		assertThat(run(authenticated("/api/v1/tenant/transactions")).passed()).isTrue();
	}

	@Test
	void anEmptyPermissionSetIsDenied() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfTenantUser(77L)).thenReturn(Set.of());

		Outcome outcome = run(authenticated("/api/v1/tenant/transactions"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
	}

	@Test
	void theAuthenticatedOnlyMarkerPassesWithoutAnyLookup() throws Exception {
		resolves(fixture("authenticatedOnly"));

		Outcome outcome = run(authenticated("/api/v1/tenant/me"));

		assertThat(outcome.passed()).isTrue();
		verifyNoInteractions(permissions);
	}

	@Test
	void anUnannotatedHandlerIsDeniedByDefaultWithNoRequiredPermissionAndOneWarning(CapturedOutput output) throws Exception {
		resolves(fixture("unannotated"));

		for (int i = 0; i < 3; i++) {
			Outcome outcome = run(authenticated("/api/v1/tenant/forgotten"));
			assertThat(outcome.passed()).isFalse();
			assertThat(outcome.response().getStatus()).isEqualTo(403);
			JsonNode body = body(outcome);
			assertThat(body.get("detail").asString()).isEqualTo(DENIED);
			assertThat(body.has("requiredPermission")).isFalse();
		}
		verifyNoInteractions(permissions);
		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("Fixtures#unannotated")).count())
				.isEqualTo(1);
	}

	@Test
	void aHandlerThatIsNotAControllerMethodIsDenied() throws Exception {
		resolves((Runnable) () -> {
		});

		Outcome outcome = run(authenticated("/api/v1/tenant/anything"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
	}

	@Test
	void whenBothMarkersAreGivenThePermissionWinsSoTheStricterRuleApplies() throws Exception {
		resolves(fixture("both"));
		when(permissions.effectivePermissionsOfTenantUser(77L)).thenReturn(Set.of());

		Outcome outcome = run(authenticated("/api/v1/tenant/both"));

		assertThat(outcome.passed()).isFalse();
		assertThat(body(outcome).get("requiredPermission").asString()).isEqualTo("reports:read");
	}

	@Test
	void thePlatformFilterNeverTreatsTheAuthenticatedOnlyMarkerAsAPass() throws Exception {
		PermissionEnforcementFilter platform = new PermissionEnforcementFilter(() -> mapping, () -> permissions);
		resolves(fixture("authenticatedOnly"));
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tenants");
		request.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(UUID.randomUUID()));
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		platform.doFilter(request, response, chain);

		assertThat(chain.getRequest()).isNull();
		assertThat(response.getStatus()).isEqualTo(403);
		verifyNoInteractions(permissions);
	}

	@Test
	void withoutAMappingOrAServiceEverythingIsDenied() throws Exception {
		resolves(fixture("annotated"));
		assertThat(run(new TenantPermissionEnforcementFilter(() -> null, () -> permissions),
				authenticated("/api/v1/tenant/transactions")).response().getStatus()).isEqualTo(403);
		assertThat(run(new TenantPermissionEnforcementFilter(() -> mapping, () -> null),
				authenticated("/api/v1/tenant/transactions")).response().getStatus()).isEqualTo(403);
	}

	@Test
	void noHandlerOrAMismatchPassesUntouchedSoSpringAnswers() throws Exception {
		when(mapping.getHandler(any())).thenReturn(null);
		assertThat(run(authenticated("/api/v1/tenant/nothing")).passed()).isTrue();
		when(mapping.getHandler(any())).thenThrow(new HttpRequestMethodNotSupportedException("DELETE"));
		assertThat(run(authenticated("/api/v1/tenant/transactions")).passed()).isTrue();
		verifyNoInteractions(permissions);
	}

	@Test
	void aRequestWithoutATenantPrincipalIsNeverChecked() throws Exception {
		resolves(fixture("annotated"));
		MockHttpServletRequest anonymous = new MockHttpServletRequest("GET", "/api/v1/tenant/transactions");
		assertThat(run(anonymous).passed()).isTrue();
		// a platform principal is not a tenant principal either (the tenant authentication filter answered it already)
		MockHttpServletRequest platform = new MockHttpServletRequest("GET", "/api/v1/tenant/transactions");
		platform.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(UUID.randomUUID()));
		assertThat(run(platform).passed()).isTrue();
		MockHttpServletRequest foreign = new MockHttpServletRequest("GET", "/api/v1/tenant/transactions");
		foreign.setAttribute(TenantContext.ATTRIBUTE, "someone");
		assertThat(run(foreign).passed()).isTrue();
		verifyNoInteractions(permissions);
		verify(mapping, never()).getHandler(any());
	}

	@Test
	void aDatabaseOutageAnswersTheStandard503AndNeverAllows(CapturedOutput output) throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfTenantUser(77L))
				.thenThrow(new DataAccessResourceFailureException("jdbc:postgresql://secret-host:5432/billing refused"));

		Outcome outcome = run(authenticated("/api/v1/tenant/transactions"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(503);
		assertThat(outcome.response().getHeader("Retry-After")).isEqualTo("5");
		assertThat(body(outcome).get("detail").asString()).isEqualTo("The service is temporarily unavailable. Please retry.");
		assertThat(outcome.response().getContentAsString()).doesNotContain("secret-host");
		assertThat(output.getAll()).doesNotContain("secret-host");
	}

	@Test
	void anUnexpectedFailureIsA403WithTheFixedTextAndOneCollapsedWarning(CapturedOutput output) throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfTenantUser(77L))
				.thenThrow(new IllegalStateException("password=hunter2 for " + principal));

		for (int i = 0; i < 4; i++) {
			Outcome outcome = run(authenticated("/api/v1/tenant/transactions"));
			assertThat(outcome.passed()).isFalse();
			assertThat(outcome.response().getStatus()).isEqualTo(403);
			assertThat(body(outcome).get("requiredPermission").asString()).isEqualTo("transactions:read");
			assertThat(outcome.response().getContentAsString()).doesNotContain("hunter2");
		}
		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("IllegalStateException")).count())
				.isEqualTo(1);
		assertThat(output.getAll()).doesNotContain("hunter2").doesNotContain(principal.publicId().toString());
	}

	@Test
	void aFailureResolvingTheHandlerIsADenialNotAPass() throws Exception {
		when(mapping.getHandler(any())).thenThrow(new IllegalStateException("boom"));

		Outcome outcome = run(authenticated("/api/v1/tenant/transactions"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
	}
}
