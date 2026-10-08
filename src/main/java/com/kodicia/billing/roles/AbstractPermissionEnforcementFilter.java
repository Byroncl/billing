package com.kodicia.billing.roles;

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
 * The core both permission filters share ({@link PermissionEnforcementFilter} for staff, {@link TenantPermissionEnforcementFilter}
 * for the tenant portal): resolve the handler Spring MVC will run with the application's own
 * {@code RequestMappingHandlerMapping} (so whatever spelling of the path resolves to a handler is judged by that handler's
 * annotation, never by a second path parser), then:
 * <ul>
 * <li>no handler (Spring will answer 404) or a mismatch of method or media type (405, 415, 406): the request passes untouched;</li>
 * <li>a handler WITHOUT {@link RequiresPermission} (or one that is not a controller method), and without the explicit
 * {@link AuthenticatedOnly} marker where the subclass accepts it: DENY BY DEFAULT, 403 with the fixed detail and no
 * {@code requiredPermission}, one WARN per handler naming only the handler;</li>
 * <li>{@link AuthenticatedOnly} (tenant portal only): the request passes with NO permission lookup; the user was already
 * authenticated by the authentication filter;</li>
 * <li>an annotated handler: the effective permission set of the user is read with ONE statement per request, never cached, so a
 * role change takes effect on the next request with the same token; a missing code is 403 with the fixed detail
 * {@code "The required permission is missing."} and the extension {@code requiredPermission}; nothing else;</li>
 * <li>FAIL CLOSED: a connection failure of the lookup is the standard 503 ({@link DatabaseFailures}); any other failure (of the
 * lookup or of resolving the handler) is the same 403, with one collapsed WARN carrying the class name only.</li>
 * </ul>
 * The mapping is a supplier so the filter can be registered before the MVC infrastructure exists and so tests can pass fakes;
 * an unavailable one denies.
 */
abstract class AbstractPermissionEnforcementFilter extends OncePerRequestFilter {

	/** Fixed on purpose: never says what the user does hold. */
	static final String DETAIL = "The required permission is missing.";
	/** The extension property of the 403 body that carries the code that was required. */
	static final String REQUIRED_PERMISSION = "requiredPermission";

	private static final Logger log = LoggerFactory.getLogger(AbstractPermissionEnforcementFilter.class);
	private static final long COLLAPSE_NANOS = 30_000_000_000L;

	private final Supplier<RequestMappingHandlerMapping> mapping;
	private final boolean acceptsAuthenticatedOnly;
	private final String deniedByDefaultMessage;
	private final String failureMessage;
	private final String lookupSource;
	private final ObjectMapper json = new ObjectMapper();
	/** Handlers already reported as unmapped (one WARN each) and the last time an unexpected failure was reported. */
	private final Set<String> reportedUnmapped = ConcurrentHashMap.newKeySet();
	private final AtomicLong lastFailureLog = new AtomicLong(System.nanoTime() - COLLAPSE_NANOS - 1);

	AbstractPermissionEnforcementFilter(Supplier<RequestMappingHandlerMapping> mapping, boolean acceptsAuthenticatedOnly,
			String deniedByDefaultMessage, String failureMessage, String lookupSource) {
		this.mapping = mapping;
		this.acceptsAuthenticatedOnly = acceptsAuthenticatedOnly;
		this.deniedByDefaultMessage = deniedByDefaultMessage;
		this.failureMessage = failureMessage;
		this.lookupSource = lookupSource;
	}

	/** The permission codes the authenticated caller of {@code request} holds right now: ONE statement, no cache. */
	abstract Set<String> heldPermissions(HttpServletRequest request);

	/** What the handler resolution found. */
	private sealed interface Resolution permits NoHandler, Denied, Open, Required {
	}

	private record NoHandler() implements Resolution {
	}

	/** Deny by default (unmapped) or fail closed (resolution failed): no code is promised. */
	private record Denied() implements Resolution {
	}

	/** Explicitly declared "authenticated only". */
	private record Open() implements Resolution {
	}

	private record Required(String code) implements Resolution {
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Resolution resolution = resolve(request);
		if (resolution instanceof NoHandler || resolution instanceof Open) {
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
			Set<String> held = heldPermissions(request);
			granted = held != null && held.contains(code);
		}
		catch (RuntimeException e) {
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.failClosed(request, response, e, lookupSource);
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
				if (acceptsAuthenticatedOnly && method.hasMethodAnnotation(AuthenticatedOnly.class)) {
					return new Open();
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
			log.warn("{}: {}", deniedByDefaultMessage, handlerName);
		}
	}

	/** One WARN per interval whatever the number of failing requests: the class name only, never a message. */
	private void reportUnexpected(Exception failure) {
		long now = System.nanoTime();
		long last = lastFailureLog.get();
		if (now - last > COLLAPSE_NANOS && lastFailureLog.compareAndSet(last, now)) {
			log.warn("{} check failed ({}); the request is denied", failureMessage, failure.getClass().getSimpleName());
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
