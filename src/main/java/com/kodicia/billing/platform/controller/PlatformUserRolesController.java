package com.kodicia.billing.platform.controller;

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

/** The roles of a platform user (a separate controller so the account endpoints stay as they were). */
@Tag(name = "Platform users", description = "Kodicia staff accounts that can use the admin API.")
@RestController
@RequestMapping("/api/v1/platform-users/{publicId}/roles")
public class PlatformUserRolesController {

	private final UserRoleAdminService roles;

	public PlatformUserRolesController(UserRoleAdminService roles) {
		this.roles = roles;
	}

	@GetMapping
	@RequiresPermission("platform-users:read")
	@Operation(summary = "List the roles of a platform user")
	public List<RoleRef> get(@Parameter(description = "Public id of the platform user.") @PathVariable UUID publicId) {
		return roles.platformUserRoles(publicId).stream().map(RoleRef::from).toList();
	}

	@PutMapping
	@RequiresPermission("platform-users:write")
	@Operation(summary = "Replace the roles of a platform user",
			description = "The body is the WHOLE set of roles the user must hold afterwards: missing ones are removed, new ones "
					+ "added. Only PLATFORM roles (unknown role 404, a TENANT role 422). Sending the same set is a no-op. "
					+ "Takes effect on the next request of the user, even with a token that is not expired. One `ROLE_ASSIGN` or "
					+ "`ROLE_UNASSIGN` audit row per role added or removed. The last ACTIVE (active and not blocked) holder of "
					+ "SUPER_ADMIN cannot lose the role, by anyone including itself: 409.")
	public List<RoleRef> replace(@Parameter(description = "Public id of the platform user.") @PathVariable UUID publicId, @Valid @RequestBody ReplaceRolesRequest request) {
		return roles.replacePlatformUserRoles(PlatformContext.require().publicId(), publicId, request.roleIds()).stream()
				.map(RoleRef::from).toList();
	}
}
