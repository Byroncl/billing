package com.kodicia.billing.roles;

import com.kodicia.billing.auth.TenantAuthenticationFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

/**
 * THE rule of the tenant portal guard, as a pure function so a test can feed it the real application mappings and a
 * deliberately wrong fixture (the tenant twin of {@link AdminPermissionGuard}):
 *
 * <blockquote>Every handler method whose mapping can fall under the tenant prefix
 * ({@link TenantAuthenticationFilter#PREFIX}, {@code /api/v1/tenant}) must carry EXACTLY ONE of {@link RequiresPermission}
 * (with a code that exists in the TENANT catalog) or {@link AuthenticatedOnly}.</blockquote>
 *
 * <p>"Can fall under" is fail closed: the path is compared lower-case and segment by segment; a pattern is under the prefix
 * when its literal segments equal the prefix segments, or when a wildcard ({@code {x}}, {@code *}, {@code **}, {@code ?}) sits
 * where a prefix segment would be. {@code /api/v1/tenants/...} is the ADMIN prefix and is outside (its own guard covers it).
 * A look-alike such as {@code /api/v1/tenantX} that is neither under the tenant prefix nor under the admin one would be served
 * with NO authentication at all (both filters match the prefix by segment), so it is reported as a violation of its own.
 */
final class TenantPermissionGuard {

	private TenantPermissionGuard() {
	}

	/** One line per violation (empty when the handlers comply). */
	static List<String> violations(Map<RequestMappingInfo, HandlerMethod> handlers, Set<String> tenantCodes) {
		List<String> found = new ArrayList<>();
		handlers.forEach((info, handler) -> {
			List<String> patterns = AdminPermissionGuard.patternsOf(info);
			String where = handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName() + " " + patterns;
			if (patterns.stream().anyMatch(TenantPermissionGuard::isUnauthenticatedLookAlike)) {
				found.add("look-alike of the tenant prefix that no authentication filter protects: " + where);
			}
			if (patterns.stream().noneMatch(TenantPermissionGuard::mayFallUnderTheTenantPrefix)) {
				return;
			}
			RequiresPermission permission = handler.getMethodAnnotation(RequiresPermission.class);
			boolean authenticatedOnly = handler.hasMethodAnnotation(AuthenticatedOnly.class);
			if (permission == null && !authenticatedOnly) {
				found.add("missing @RequiresPermission or @AuthenticatedOnly: " + where);
			}
			else if (permission != null && authenticatedOnly) {
				found.add("both @RequiresPermission and @AuthenticatedOnly: " + where);
			}
			else if (permission != null && !tenantCodes.contains(permission.value())) {
				found.add("unknown TENANT permission '" + permission.value() + "': " + where);
			}
		});
		return found;
	}

	/** The permission codes used by the annotated handlers under the tenant prefix. */
	static Set<String> codesUsed(Map<RequestMappingInfo, HandlerMethod> handlers) {
		Set<String> codes = new TreeSet<>();
		handlers.forEach((info, handler) -> {
			RequiresPermission permission = handler.getMethodAnnotation(RequiresPermission.class);
			if (permission != null && AdminPermissionGuard.patternsOf(info).stream()
					.anyMatch(TenantPermissionGuard::mayFallUnderTheTenantPrefix)) {
				codes.add(permission.value());
			}
		});
		return codes;
	}

	static boolean mayFallUnderTheTenantPrefix(String pattern) {
		String[] segments = pattern.toLowerCase(Locale.ROOT).split("/");
		String[] wanted = TenantAuthenticationFilter.PREFIX.toLowerCase(Locale.ROOT).split("/");
		for (int i = 1; i < wanted.length; i++) {
			if (i >= segments.length) {
				return false;
			}
			String segment = segments[i];
			if (isWildcard(segment)) {
				return true;
			}
			if (!segment.equals(wanted[i])) {
				return false;
			}
		}
		return true;
	}

	/** Begins with the prefix text at the last prefix position, but is neither the prefix nor the admin {@code tenants}. */
	static boolean isUnauthenticatedLookAlike(String pattern) {
		String[] segments = pattern.toLowerCase(Locale.ROOT).split("/");
		String[] wanted = TenantAuthenticationFilter.PREFIX.toLowerCase(Locale.ROOT).split("/");
		for (int i = 1; i < wanted.length; i++) {
			if (i >= segments.length) {
				return false;
			}
			String segment = segments[i];
			if (isWildcard(segment) || segment.equals(wanted[i])) {
				continue;
			}
			return i == wanted.length - 1 && segment.startsWith(wanted[i]) && !segment.startsWith("tenants");
		}
		return false;
	}

	private static boolean isWildcard(String segment) {
		return segment.contains("{") || segment.contains("*") || segment.contains("?");
	}
}
