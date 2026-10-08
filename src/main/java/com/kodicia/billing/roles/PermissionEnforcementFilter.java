package com.kodicia.billing.roles;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.auth.PlatformPrincipal;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The platform permission check of the admin API. It runs AFTER {@code PlatformAuthenticationFilter} (order 8) and after
 * the per user rate limiter (order 12), see {@link PermissionEnforcementConfig#ORDER}, and it only acts on a request that
 * carries the {@link PlatformPrincipal} that filter sets after a successful authentication: an unauthenticated request
 * already got its 401, a tenant token its 403, and neither ever reaches this code.
 *
 * <p>The rules (handler resolution, deny by default, ONE statement per request through
 * {@link EffectivePermissionService#effectivePermissionsOfPlatformUserByPublicId}, never cached, fail closed with the standard
 * 503 or a 403) are in {@link AbstractPermissionEnforcementFilter}, which the tenant portal filter shares. The collaborators
 * are suppliers so tests can pass fakes; an unavailable one denies. Here {@link AuthenticatedOnly} means nothing: every admin
 * handler needs a permission.
 */
public class PermissionEnforcementFilter extends AbstractPermissionEnforcementFilter {

	/** Fixed on purpose: never says what the user does hold. */
	public static final String DETAIL = AbstractPermissionEnforcementFilter.DETAIL;
	/** The extension property of the 403 body that carries the code that was required. */
	public static final String REQUIRED_PERMISSION = AbstractPermissionEnforcementFilter.REQUIRED_PERMISSION;

	private final Supplier<EffectivePermissionService> permissions;

	public PermissionEnforcementFilter(Supplier<RequestMappingHandlerMapping> mapping,
			Supplier<EffectivePermissionService> permissions) {
		super(mapping, false, "Admin handler without @RequiresPermission denied by default", "Platform permission",
				"platform permission lookup");
		this.permissions = permissions;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !(request.getAttribute(PlatformContext.ATTRIBUTE) instanceof PlatformPrincipal);
	}

	@Override
	Set<String> heldPermissions(HttpServletRequest request) {
		PlatformPrincipal principal = (PlatformPrincipal) request.getAttribute(PlatformContext.ATTRIBUTE);
		EffectivePermissionService service = permissions.get();
		if (service == null) {
			throw new IllegalStateException("No permission service");
		}
		return service.effectivePermissionsOfPlatformUserByPublicId(principal.publicId());
	}
}
