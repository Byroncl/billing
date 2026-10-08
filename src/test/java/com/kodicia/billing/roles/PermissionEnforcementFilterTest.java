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
import org.springframework.web.util.ServletRequestPathUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The permission filter in isolation (no Spring context): what it does for every kind of handler resolution and every
 * kind of failure of the lookup. The real endpoints, the real database and the statement count are in
 * {@link PermissionEnforcementHttpTest}.
 */
@ExtendWith(OutputCaptureExtension.class)
class PermissionEnforcementFilterTest {

	/** Handlers of the fixture world: annotated, annotated twice with other codes, and forgotten. */
	static class Fixtures {
		@RequiresPermission("tenants:write")
		@GetMapping("/api/v1/tenants")
		public void annotated() {
		}

		@GetMapping("/api/v1/admin/forgotten")
		public void unannotated() {
		}
	}

	private static final String DENIED = "The required permission is missing.";
	private final ObjectMapper json = new ObjectMapper();
	private final UUID user = UUID.randomUUID();

	private RequestMappingHandlerMapping mapping;
	private EffectivePermissionService permissions;
	private PermissionEnforcementFilter filter;

	@BeforeEach
	void setUp() {
		mapping = mock(RequestMappingHandlerMapping.class);
		permissions = mock(EffectivePermissionService.class);
		filter = new PermissionEnforcementFilter(() -> mapping, () -> permissions);
	}

	private HandlerMethod fixture(String name) throws Exception {
		return new HandlerMethod(new Fixtures(), Fixtures.class.getMethod(name));
	}

	private void resolves(Object handler) throws Exception {
		when(mapping.getHandler(any())).thenReturn(new HandlerExecutionChain(handler));
	}

	private MockHttpServletRequest authenticated(String method, String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
		request.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(user));
		return request;
	}

	private record Outcome(MockHttpServletResponse response, MockFilterChain chain) {
		boolean passed() {
			return chain.getRequest() != null;
		}
	}

	private Outcome run(MockHttpServletRequest request) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(request, response, chain);
		return new Outcome(response, chain);
	}

	private JsonNode body(Outcome outcome) throws Exception {
		return json.readTree(outcome.response().getContentAsString());
	}

	// ---------------------------------------------------------------------------------------------- the 403

	@Test
	void aMissingPermissionIs403ProblemJsonWithTheFixedDetailAndTheRequiredCodeOnly() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfPlatformUserByPublicId(user)).thenReturn(Set.of("tenants:read"));

		Outcome outcome = run(authenticated("GET", "/api/v1/tenants"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
		assertThat(outcome.response().getContentType()).startsWith("application/problem+json");
		JsonNode body = body(outcome);
		assertThat(body.get("status").asInt()).isEqualTo(403);
		assertThat(body.get("title").asString()).isEqualTo("Forbidden");
		assertThat(body.get("detail").asString()).isEqualTo(DENIED);
		assertThat(body.get("requiredPermission").asString()).isEqualTo("tenants:write");
		assertThat(body.get("instance").asString()).isEqualTo("/api/v1/tenants");
		assertThat(body.propertyNames())
				.containsExactlyInAnyOrder("type", "title", "status", "detail", "instance", "requiredPermission");
		// nothing about the caller or about what it does hold
		assertThat(outcome.response().getContentAsString()).doesNotContain(user.toString()).doesNotContain("tenants:read");
	}

	@Test
	void aHeldPermissionLetsTheRequestThrough() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfPlatformUserByPublicId(user)).thenReturn(Set.of("tenants:write", "x:read"));

		Outcome outcome = run(authenticated("GET", "/api/v1/tenants"));

		assertThat(outcome.passed()).isTrue();
		assertThat(outcome.response().getStatus()).isEqualTo(200);
	}

	@Test
	void anEmptyPermissionSetIsDeniedEarlyStartupNeverAllows() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfPlatformUserByPublicId(user)).thenReturn(Set.of());

		Outcome outcome = run(authenticated("GET", "/api/v1/tenants"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
		assertThat(body(outcome).get("requiredPermission").asString()).isEqualTo("tenants:write");
	}

	// ---------------------------------------------------------------------------------------------- deny by default

	@Test
	void anUnannotatedHandlerUnderAnAdminPrefixIsDeniedByDefaultWithNoRequiredPermission(CapturedOutput output)
			throws Exception {
		resolves(fixture("unannotated"));

		Outcome outcome = run(authenticated("GET", "/api/v1/admin/forgotten"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
		assertThat(outcome.response().getContentType()).startsWith("application/problem+json");
		JsonNode body = body(outcome);
		assertThat(body.get("detail").asString()).isEqualTo(DENIED);
		assertThat(body.has("requiredPermission")).as("no code is promised for an unmapped handler").isFalse();
		verifyNoInteractions(permissions);
		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("Fixtures#unannotated")).count())
				.as("one WARN naming the handler").isEqualTo(1);
	}

	@Test
	void theDenyByDefaultWarningIsLoggedOncePerHandlerNotOncePerRequest(CapturedOutput output) throws Exception {
		resolves(fixture("unannotated"));
		for (int i = 0; i < 5; i++) {
			run(authenticated("GET", "/api/v1/admin/forgotten"));
		}
		assertThat(output.getAll().lines().filter(l -> l.contains("Fixtures#unannotated")).count()).isEqualTo(1);
	}

	@Test
	void aHandlerThatIsNotAControllerMethodIsDeniedToo() throws Exception {
		resolves((Runnable) () -> {
		});

		Outcome outcome = run(authenticated("OPTIONS", "/api/v1/tenants"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
		assertThat(body(outcome).has("requiredPermission")).isFalse();
	}

	@Test
	void withoutAHandlerMappingAvailableEverythingIsDenied() throws Exception {
		PermissionEnforcementFilter none = new PermissionEnforcementFilter(() -> null, () -> permissions);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		none.doFilter(authenticated("GET", "/api/v1/tenants"), response, chain);

		assertThat(chain.getRequest()).isNull();
		assertThat(response.getStatus()).isEqualTo(403);
	}

	@Test
	void withoutAPermissionServiceAvailableEverythingIsDenied() throws Exception {
		PermissionEnforcementFilter none = new PermissionEnforcementFilter(() -> mapping, () -> null);
		resolves(fixture("annotated"));
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		none.doFilter(authenticated("GET", "/api/v1/tenants"), response, chain);

		assertThat(chain.getRequest()).isNull();
		assertThat(response.getStatus()).isEqualTo(403);
	}

	// ---------------------------------------------------------------------------------------------- no handler: unchanged

	@Test
	void aRequestWithNoMatchingHandlerPassesUntouchedSoSpringAnswers404() throws Exception {
		when(mapping.getHandler(any())).thenReturn(null);

		Outcome outcome = run(authenticated("GET", "/api/v1/admin/nothing"));

		assertThat(outcome.passed()).isTrue();
		verifyNoInteractions(permissions);
	}

	@Test
	void aMethodOrMediaTypeMismatchPassesUntouchedSoSpringAnswers405Or415() throws Exception {
		when(mapping.getHandler(any())).thenThrow(new HttpRequestMethodNotSupportedException("DELETE"));

		Outcome outcome = run(authenticated("DELETE", "/api/v1/tenants/x"));

		assertThat(outcome.passed()).isTrue();
		verifyNoInteractions(permissions);
	}

	@Test
	void aFailureWhileResolvingTheHandlerIsADenialNotAPass(CapturedOutput output) throws Exception {
		when(mapping.getHandler(any())).thenThrow(new IllegalStateException("secret-internal-detail"));

		Outcome outcome = run(authenticated("GET", "/api/v1/tenants"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(403);
		assertThat(output.getAll()).contains("IllegalStateException").doesNotContain("secret-internal-detail");
	}

	// ---------------------------------------------------------------------------------------------- who it applies to

	@Test
	void aRequestWithoutAnAuthenticatedPlatformPrincipalIsNeverChecked() throws Exception {
		// 401 and the tenant-token 403 are answered by PlatformAuthenticationFilter, which stops the chain: this filter
		// only ever sees requests that carry its principal, and ignores any other
		resolves(fixture("annotated"));
		MockHttpServletRequest anonymous = new MockHttpServletRequest("GET", "/api/v1/tenants");

		Outcome outcome = run(anonymous);

		assertThat(outcome.passed()).isTrue();
		verifyNoInteractions(permissions);
		verify(mapping, never()).getHandler(any());
	}

	@Test
	void aForeignObjectInThePrincipalAttributeIsNotAPrincipal() throws Exception {
		resolves(fixture("annotated"));
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tenants");
		request.setAttribute(PlatformContext.ATTRIBUTE, "someone");

		Outcome outcome = run(request);

		assertThat(outcome.passed()).isTrue();
		verifyNoInteractions(permissions);
	}

	@Test
	void theRequestPathAttributeIsRestoredAfterTheHandlerWasResolved() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfPlatformUserByPublicId(user)).thenReturn(Set.of("tenants:write"));
		MockHttpServletRequest request = authenticated("GET", "/api/v1/tenants");

		run(request);

		assertThat(request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE)).isNull();
	}

	// ---------------------------------------------------------------------------------------------- failures of the lookup

	@Test
	void aDatabaseOutageAnswersTheStandard503AndNeverAllows(CapturedOutput output) throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfPlatformUserByPublicId(user))
				.thenThrow(new DataAccessResourceFailureException("jdbc:postgresql://secret-host:5432/billing refused"));

		Outcome outcome = run(authenticated("GET", "/api/v1/tenants"));

		assertThat(outcome.passed()).isFalse();
		assertThat(outcome.response().getStatus()).isEqualTo(503);
		assertThat(outcome.response().getHeader("Retry-After")).isEqualTo("5");
		assertThat(outcome.response().getContentType()).startsWith("application/problem+json");
		assertThat(body(outcome).get("detail").asString()).isEqualTo("The service is temporarily unavailable. Please retry.");
		assertThat(outcome.response().getContentAsString()).doesNotContain("secret-host");
		assertThat(output.getAll()).doesNotContain("secret-host");
	}

	@Test
	void anUnexpectedFailureOfTheLookupIsA403WithTheSameFixedTextAndOneCollapsedWarning(CapturedOutput output)
			throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfPlatformUserByPublicId(user))
				.thenThrow(new IllegalStateException("password=hunter2 for " + user));

		for (int i = 0; i < 4; i++) {
			Outcome outcome = run(authenticated("GET", "/api/v1/tenants"));
			assertThat(outcome.passed()).isFalse();
			assertThat(outcome.response().getStatus()).isEqualTo(403);
			JsonNode body = body(outcome);
			assertThat(body.get("detail").asString()).isEqualTo(DENIED);
			assertThat(body.get("requiredPermission").asString()).isEqualTo("tenants:write");
			assertThat(outcome.response().getContentAsString()).doesNotContain("hunter2");
		}
		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("IllegalStateException")).count())
				.as("collapsed to one line").isEqualTo(1);
		assertThat(output.getAll()).doesNotContain("hunter2").doesNotContain(user.toString());
	}

	@Test
	void aFailureInTheChainAfterAGrantIsNotSwallowedAsADenial() throws Exception {
		resolves(fixture("annotated"));
		when(permissions.effectivePermissionsOfPlatformUserByPublicId(user)).thenReturn(Set.of("tenants:write"));
		MockHttpServletResponse response = new MockHttpServletResponse();
		jakarta.servlet.FilterChain failing = (req, res) -> {
			throw new IllegalStateException("downstream");
		};

		org.assertj.core.api.Assertions.assertThatThrownBy(
				() -> filter.doFilter(authenticated("GET", "/api/v1/tenants"), response, failing))
				.isInstanceOf(IllegalStateException.class).hasMessage("downstream");
		assertThat(response.getStatus()).isEqualTo(200);
	}
}
