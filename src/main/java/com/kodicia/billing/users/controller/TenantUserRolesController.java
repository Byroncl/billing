package com.kodicia.billing.users.controller;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.roles.dto.ReplaceRolesRequest;
import com.kodicia.billing.roles.dto.RoleRef;
import com.kodicia.billing.roles.service.UserRoleAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The roles of a tenant user (a separate controller so the user endpoints stay as they were). */
@Tag(name = "Users", description = "Users of a tenant.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/users/{userPublicId}/roles")
public class TenantUserRolesController {

	private final UserRoleAdminService roles;

	public TenantUserRolesController(UserRoleAdminService roles) {
		this.roles = roles;
	}

	@GetMapping
	@RequiresPermission("users:read")
	@Operation(summary = "List the roles of a user of a tenant",
			description = "The user must belong to the tenant in the path (otherwise 404).")
	public List<RoleRef> get(@Parameter(description = "Public id of the tenant.") @PathVariable UUID tenantPublicId,
			@Parameter(description = "Public id of the user; it must belong to the tenant.") @PathVariable UUID userPublicId) {
		return roles.tenantUserRoles(tenantPublicId, userPublicId).stream().map(RoleRef::from).toList();
	}

	@PutMapping
	@RequiresPermission("users:write")
	@Operation(summary = "Replace the roles of a user of a tenant",
			description = "The body is the WHOLE set of roles the user must hold afterwards: missing ones are removed, new ones "
					+ "added. A tenant user may hold only TENANT roles that are global or owned by its OWN tenant: a role of "
					+ "another tenant or a PLATFORM role is a 422, an unknown role a 404, a user that does not belong to the tenant "
					+ "in the path a 404. Sending the same set is a no-op. One `ROLE_ASSIGN` or `ROLE_UNASSIGN` audit row per role "
					+ "added or removed.")
	public List<RoleRef> replace(@Parameter(description = "Public id of the tenant.") @PathVariable UUID tenantPublicId,
			@Parameter(description = "Public id of the user; it must belong to the tenant.") @PathVariable UUID userPublicId,
			@Valid @RequestBody ReplaceRolesRequest request) {
		return roles.replaceTenantUserRoles(PlatformContext.require().publicId(), tenantPublicId, userPublicId, request.roleIds())
				.stream().map(RoleRef::from).toList();
	}
}
