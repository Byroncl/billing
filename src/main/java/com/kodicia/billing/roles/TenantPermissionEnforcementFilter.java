package com.kodicia.billing.roles;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The tenant permission check of the tenant portal ({@code /api/v1/tenant/**}). It runs AFTER
 * {@code TenantAuthenticationFilter} (order 14) and after the per tenant user limiter (15), see
 * {@link PermissionEnforcementConfig#TENANT_ORDER}, and it only acts on a request that carries the {@link TenantPrincipal}
 * that filter sets once the token and the LIVE user and tenant were verified: an unauthenticated request already got its 401
 * and a platform token its 403.
 *
 * <p>The same rules as the platform filter ({@link AbstractPermissionEnforcementFilter}), with the TENANT scope: a handler
 * under the prefix must carry {@link RequiresPermission} with a TENANT catalog code (the caller's effective TENANT permissions
 * are read with ONE statement per request, {@link EffectivePermissionService#effectivePermissionsOfTenantUser}, never
 * cached) or the explicit {@link AuthenticatedOnly} marker (no lookup at all); an unannotated handler is denied by default.
 * The 403 body has exactly the shape of the admin one.
 */
public class TenantPermissionEnforcementFilter extends AbstractPermissionEnforcementFilter {

	private final Supplier<EffectivePermissionService> permissions;

	public TenantPermissionEnforcementFilter(Supplier<RequestMappingHandlerMapping> mapping,
			Supplier<EffectivePermissionService> permissions) {
		super(mapping, true, "Tenant portal handler without @RequiresPermission or @AuthenticatedOnly denied by default",
				"Tenant permission", "tenant permission lookup");
		this.permissions = permissions;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !(request.getAttribute(TenantContext.ATTRIBUTE) instanceof TenantPrincipal);
	}

	@Override
	Set<String> heldPermissions(HttpServletRequest request) {
		TenantPrincipal principal = (TenantPrincipal) request.getAttribute(TenantContext.ATTRIBUTE);
		EffectivePermissionService service = permissions.get();
		if (service == null) {
			throw new IllegalStateException("No permission service");
		}
		return service.effectivePermissionsOfTenantUser(principal.userId());
	}
}
