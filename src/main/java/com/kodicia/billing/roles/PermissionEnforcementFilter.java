package com.kodicia.billing.roles;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.auth.PlatformPrincipal;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import com.kodicia.billing.shared.DatabaseFailures;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;
import tools.jackson.databind.ObjectMapper;

/**
 * The platform permission check of the admin API. It runs AFTER {@code PlatformAuthenticationFilter} (order 8) and after
 * the per user rate limiter (order 12), see {@link PermissionEnforcementConfig#ORDER}, and it only acts on a request that
 * carries the {@link PlatformPrincipal} that filter sets after a successful authentication: an unauthenticated request
 * already got its 401, a tenant token its 403, and neither ever reaches this code.
 *
 * <p>For such a request it asks the application's own {@code RequestMappingHandlerMapping} which handler Spring MVC will
 * run (so whatever spelling of the path resolves to a handler is judged by that handler's annotation, never by a second
 * path parser), then:
 * <ul>
 * <li>no handler (Spring will answer 404) or a mismatch of method or media type (405, 415, 406): the request passes
 * untouched and Spring gives its own answer; nothing of the application runs;</li>
 * <li>a handler WITHOUT {@link RequiresPermission} (or one that is not a controller method): DENY BY DEFAULT, 403 with the
 * fixed detail and no {@code requiredPermission}, one WARN per handler naming only the handler;</li>
 * <li>an annotated handler: the effective PLATFORM permission set of the user is read with ONE statement per request
 * ({@link EffectivePermissionService#effectivePermissionsOfPlatformUserByPublicId}), never cached, so a role change takes
 * effect on the next request with the same token; a missing code is 403 with the fixed detail
 * {@code "The required permission is missing."} and the extension {@code requiredPermission}; nothing else;</li>
 * <li>FAIL CLOSED: a connection failure of the lookup is the standard 503 ({@link DatabaseFailures}); any other failure
 * (of the lookup or of resolving the handler) is the same 403, with one collapsed WARN carrying the class name only.</li>
 * </ul>
 * The collaborators are suppliers so the filter can be registered before the MVC infrastructure exists and so tests can
 * pass fakes; an unavailable one denies.
 */
public class PermissionEnforcementFilter extends OncePerRequestFilter {

	/** Fixed on purpose: never says what the user does hold. */
	public static final String DETAIL = "The required permission is missing.";
	/** The extension property of the 403 body that carries the code that was required. */
	public static final String REQUIRED_PERMISSION = "requiredPermission";

	private static final Logger log = LoggerFactory.getLogger(PermissionEnforcementFilter.class);
	private static final long COLLAPSE_NANOS = 30_000_000_000L;

	private final Supplier<RequestMappingHandlerMapping> mapping;
	private final Supplier<EffectivePermissionService> permissions;
	private final ObjectMapper json = new ObjectMapper();
	/** Handlers already reported as unmapped (one WARN each) and the last time an unexpected failure was reported. */
	private final Set<String> reportedUnmapped = ConcurrentHashMap.newKeySet();
	private final AtomicLong lastFailureLog = new AtomicLong(System.nanoTime() - COLLAPSE_NANOS - 1);

	public PermissionEnforcementFilter(Supplier<RequestMappingHandlerMapping> mapping,
			Supplier<EffectivePermissionService> permissions) {
		this.mapping = mapping;
		this.permissions = permissions;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !(request.getAttribute(PlatformContext.ATTRIBUTE) instanceof PlatformPrincipal);
	}

	/** What the handler resolution found. */
	private sealed interface Resolution permits NoHandler, Denied, Required {
	}

	private record NoHandler() implements Resolution {
	}

	/** Deny by default (unmapped) or fail closed (resolution failed): no code is promised. */
	private record Denied() implements Resolution {
	}

	private record Required(String code) implements Resolution {
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		PlatformPrincipal principal = (PlatformPrincipal) request.getAttribute(PlatformContext.ATTRIBUTE);
		Resolution resolution = resolve(request);
		if (resolution instanceof NoHandler) {
			chain.doFilter(request, response);
			return;
		}
		if (resolution instanceof Denied) {
			deny(request, response, null);
			return;
		}
		String code = ((Required) resolution).code();
		boolean granted;
		try {
			EffectivePermissionService service = permissions.get();
			if (service == null) {
				throw new IllegalStateException("No permission service");
			}
			Set<String> held = service.effectivePermissionsOfPlatformUserByPublicId(principal.publicId());
			granted = held != null && held.contains(code);
		}
		catch (RuntimeException e) {
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.failClosed(request, response, e, "platform permission lookup");
				return;
			}
			reportUnexpected(e);
			deny(request, response, code);
			return;
		}
		if (!granted) {
			deny(request, response, code);
			return;
		}
		chain.doFilter(request, response);
	}

	private Resolution resolve(HttpServletRequest request) {
		RequestMappingHandlerMapping handlerMapping = mapping.get();
		if (handlerMapping == null) {
			reportUnexpected(new IllegalStateException("No handler mapping"));
			return new Denied();
		}
		// What DispatcherServlet does around its own lookup: the mapping needs the parsed request path, and the previous
		// value (none, in a filter) is put back so the servlet starts from a clean request.
		Object previousPath = request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
		try {
			ServletRequestPathUtils.parseAndCache(request);
			HandlerExecutionChain found = handlerMapping.getHandler(request);
			if (found == null) {
				return new NoHandler();
			}
			Object handler = found.getHandler();
			if (handler instanceof HandlerMethod method) {
				RequiresPermission annotation = method.getMethodAnnotation(RequiresPermission.class);
				if (annotation != null) {
					return new Required(annotation.value());
				}
				reportUnmapped(method.getBeanType().getSimpleName() + "#" + method.getMethod().getName());
				return new Denied();
			}
			reportUnmapped(handler.getClass().getSimpleName());
			return new Denied();
		}
		catch (ServletException e) {
			// 405 / 415 / 406 / 400 raised by the mapping itself: no handler would run; Spring raises the same again
			return new NoHandler();
		}
		catch (Exception e) {
			reportUnexpected(e);
			return new Denied();
		}
		finally {
			if (previousPath == null) {
				request.removeAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
			}
			else {
				request.setAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE, previousPath);
			}
		}
	}

	private void reportUnmapped(String handlerName) {
		if (reportedUnmapped.add(handlerName)) {
			log.warn("Admin handler without @RequiresPermission denied by default: {}", handlerName);
		}
	}

	/** One WARN per interval whatever the number of failing requests: the class name only, never a message. */
	private void reportUnexpected(Exception failure) {
		long now = System.nanoTime();
		long last = lastFailureLog.get();
		if (now - last > COLLAPSE_NANOS && lastFailureLog.compareAndSet(last, now)) {
			log.warn("Platform permission check failed ({}); the request is denied", failure.getClass().getSimpleName());
		}
	}

	private void deny(HttpServletRequest request, HttpServletResponse response, String requiredPermission)
			throws IOException {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("type", "about:blank");
		body.put("title", HttpStatus.FORBIDDEN.getReasonPhrase());
		body.put("status", HttpStatus.FORBIDDEN.value());
		body.put("detail", DETAIL);
		body.put("instance", request.getRequestURI());
		if (requiredPermission != null) {
			body.put(REQUIRED_PERMISSION, requiredPermission);
		}
		response.setStatus(HttpStatus.FORBIDDEN.value());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write(json.writeValueAsString(body));
	}
}
