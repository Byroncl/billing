package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import com.kodicia.billing.roles.service.RoleNameLookup;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.domain.UserNotFoundException;
import com.kodicia.billing.users.repository.UserRepository;
import java.util.List;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds {@code GET /api/v1/tenant/me}: the live user and tenant of the principal (loaded by the internal ids the
 * authentication filter just verified), the role names and the effective permissions, each read with the existing services
 * (nothing is duplicated and nothing is cached).
 */
@Service
public class TenantProfileService {

	private final UserRepository users;
	private final TenantRepository tenants;
	private final RoleNameLookup roleNames;
	private final EffectivePermissionService permissions;

	public TenantProfileService(UserRepository users, TenantRepository tenants, RoleNameLookup roleNames,
			EffectivePermissionService permissions) {
		this.users = users;
		this.tenants = tenants;
		this.roleNames = roleNames;
		this.permissions = permissions;
	}

	@Transactional(readOnly = true)
	public TenantMeResponse me(TenantPrincipal principal) {
		User user = users.findByPublicIdAndTenantId(principal.publicId(), principal.tenantId())
				.orElseThrow(() -> new UserNotFoundException(principal.publicId()));
		Tenant tenant = tenants.findById(principal.tenantId()).orElseThrow(() -> new UserNotFoundException(principal.publicId()));
		List<String> roles = roleNames.tenantUserRoleNames(List.of(user.getId())).getOrDefault(user.getId(), List.of());
		List<String> codes = List.copyOf(new TreeSet<>(permissions.effectivePermissionsOfTenantUser(user.getId())));
		return new TenantMeResponse(user.getPublicId(), user.getEmail(), user.getFirstName(), user.getLastName(), user.getPhone(),
				user.getProfilePhotoUrl(), new TenantMeResponse.TenantRef(tenant.getPublicId(), tenant.getName()), roles, codes);
	}
}
