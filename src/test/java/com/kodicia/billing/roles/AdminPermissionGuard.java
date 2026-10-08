package com.kodicia.billing.roles;

import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

/**
 * THE rule of the platform permission guard, as a pure function so a test can feed it the real application mappings and
 * a deliberately wrong fixture:
 *
 * <blockquote>Every handler method whose mapping can fall under an admin prefix
 * ({@link PlatformAuthenticationFilter#PROTECTED_PREFIXES}) must carry {@link RequiresPermission} with a code that exists
 * in the PLATFORM catalog.</blockquote>
 *
 * <p>"Can fall under" is deliberately the same fail-closed reading as {@code RequestPaths.isUnderOrPrefixedBy}, which the
 * authentication filter uses: the path is compared lower-case and segment by segment; a pattern is under a prefix when its
 * literal segments equal the prefix segments, or when its segment at the last prefix position merely BEGINS with the
 * prefix text (the look-alikes {@code /api/v1/tenantsX}, {@code /api/v1/admin-not}), or when a wildcard
 * ({@code {x}}, {@code *}, {@code **}, {@code ?}) sits where a prefix segment would be, so it could match an admin
 * path ({@code /api/v1/{area}/x}, {@code /**}). A pattern that is shorter than the prefix and has no wildcard cannot match
 * a path under it and is outside. A new admin area is added to {@code PROTECTED_PREFIXES} and this guard follows.
 */
final class AdminPermissionGuard {

	private AdminPermissionGuard() {
	}

	/** One line per violation (empty when the handlers comply); never empty-handed on a missing or unknown code. */
	static List<String> violations(Map<RequestMappingInfo, HandlerMethod> handlers, Set<String> platformCodes) {
		List<String> found = new ArrayList<>();
		handlers.forEach((info, handler) -> {
			List<String> patterns = patternsOf(info);
			if (patterns.stream().noneMatch(AdminPermissionGuard::mayFallUnderAnAdminPrefix)) {
				return;
			}
			String where = handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName() + " " + patterns;
			RequiresPermission annotation = handler.getMethodAnnotation(RequiresPermission.class);
			if (annotation == null) {
				found.add("missing @RequiresPermission: " + where);
			}
			else if (!platformCodes.contains(annotation.value())) {
				found.add("unknown PLATFORM permission '" + annotation.value() + "': " + where);
			}
		});
		return found;
	}

	/** The permission codes used by the annotated handlers under an admin prefix, for the "valid codes" assertion. */
	static Set<String> codesUsed(Map<RequestMappingInfo, HandlerMethod> handlers) {
		Set<String> codes = new TreeSet<>();
		handlers.forEach((info, handler) -> {
			RequiresPermission annotation = handler.getMethodAnnotation(RequiresPermission.class);
			if (annotation != null && patternsOf(info).stream().anyMatch(AdminPermissionGuard::mayFallUnderAnAdminPrefix)) {
				codes.add(annotation.value());
			}
		});
		return codes;
	}

	static List<String> patternsOf(RequestMappingInfo info) {
		if (info.getPathPatternsCondition() != null) {
			return new ArrayList<>(info.getPathPatternsCondition().getPatternValues());
		}
		return info.getPatternsCondition() == null ? List.of() : new ArrayList<>(info.getPatternsCondition().getPatterns());
	}

	static boolean mayFallUnderAnAdminPrefix(String pattern) {
		return PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream().anyMatch(prefix -> mayFallUnder(pattern, prefix));
	}

	static boolean mayFallUnder(String pattern, String prefix) {
		String[] segments = pattern.toLowerCase(Locale.ROOT).split("/");
		String[] wanted = prefix.toLowerCase(Locale.ROOT).split("/");
		// split("/") of "/api/v1/x" gives ["", "api", "v1", "x"]: index 0 is the empty segment before the first slash.
		for (int i = 1; i < wanted.length; i++) {
			if (i >= segments.length) {
				return false;
			}
			String segment = segments[i];
			if (isWildcard(segment)) {
				return true;
			}
			if (segment.equals(wanted[i])) {
				continue;
			}
			return i == wanted.length - 1 && segment.startsWith(wanted[i]);
		}
		return true;
	}

	private static boolean isWildcard(String segment) {
		return segment.contains("{") || segment.contains("*") || segment.contains("?");
	}
}
