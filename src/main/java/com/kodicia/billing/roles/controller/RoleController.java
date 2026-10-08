package com.kodicia.billing.roles.controller;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.dto.CreateRoleRequest;
import com.kodicia.billing.roles.dto.PermissionResponse;
import com.kodicia.billing.roles.dto.RoleResponse;
import com.kodicia.billing.roles.dto.UpdateRoleRequest;
import com.kodicia.billing.roles.service.RoleAdminService;
import com.kodicia.billing.shared.InvalidQueryException;
import com.kodicia.billing.tenants.service.TenantService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The permission catalog (read only) and the roles of the platform: system roles (defined by the application, never
 * editable) and custom roles. Every operation needs {@code roles:read} or {@code roles:write}; each role change is audited in
 * the same transaction.
 */
@Tag(name = "Admin: roles and permissions", description = "The permission catalog and the roles (system and custom) that "
		+ "group permissions. Roles are given to users through the assignment endpoints of platform users and tenant users.")
@RestController
@RequestMapping("/api/v1/admin")
public class RoleController {

	private final RoleAdminService roles;
	private final TenantService tenants;

	public RoleController(RoleAdminService roles, TenantService tenants) {
		this.roles = roles;
		this.tenants = tenants;
	}

	@GetMapping("/permissions")
	@RequiresPermission("roles:read")
	@Operation(summary = "List the permission catalog",
			description = "Every permission code with its scope, a fixed description and whether it is still active. The catalog "
					+ "comes from the application code: it cannot be changed here.")
	public List<PermissionResponse> permissions(
			@Parameter(description = "Only permissions of this scope: `PLATFORM` or `TENANT`.") @RequestParam(required = false) PermissionScope scope) {
		return roles.permissions(scope).stream().map(PermissionResponse::from).toList();
	}

	@GetMapping("/roles")
	@RequiresPermission("roles:read")
	@Operation(summary = "List roles",
			description = "System and custom roles with their permission codes (not paged: a few dozen at most). With "
					+ "`tenantPublicId` the answer is what a user of that tenant may hold: the global `TENANT` roles plus the "
					+ "custom roles owned by that tenant (combining it with scope `PLATFORM` is a 400).")
	public List<RoleResponse> list(
			@Parameter(description = "Only roles of this scope: `PLATFORM` or `TENANT`.") @RequestParam(required = false) PermissionScope scope,
			@Parameter(description = "Public id of a tenant: roles that a user of this tenant may hold. Unknown tenant is a 404.") @RequestParam(required = false) UUID tenantPublicId) {
		if (tenantPublicId != null && scope == PermissionScope.PLATFORM) {
			throw new InvalidQueryException("The tenant filter only applies to TENANT roles.");
		}
		Long tenantId = tenantPublicId == null ? null : tenants.internalIdOf(tenantPublicId);
		return roles.list(scope, tenantId).stream().map(RoleResponse::from).toList();
	}

	@GetMapping("/roles/{publicId}")
	@RequiresPermission("roles:read")
	@Operation(summary = "Get a role")
	public RoleResponse get(@Parameter(description = "Public id of the role.") @PathVariable UUID publicId) {
		return RoleResponse.from(roles.get(publicId));
	}

	@PostMapping("/roles")
	@RequiresPermission("roles:write")
	@Operation(summary = "Create a custom role",
			description = "Scope `PLATFORM` creates a global role for Kodicia staff. Scope `TENANT` creates a role for tenant users: "
					+ "owned by one tenant when `tenantPublicId` is given, global (any tenant's user may hold it) when it is omitted. "
					+ "The name must be unique per scope and tenant ignoring case (409). Permissions must be active and of the scope "
					+ "of the role (422). Writes one `ROLE_CREATE` audit row in the same transaction.")
	@ApiResponse(responseCode = "201", description = "The role was created; `Location` is its URL.",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = RoleResponse.class)))
	public ResponseEntity<RoleResponse> create(@Valid @RequestBody CreateRoleRequest request) {
		Long tenantId = request.tenantPublicId() == null ? null : tenants.internalIdOf(request.tenantPublicId());
		RoleResponse body = RoleResponse.from(roles.createRole(PlatformContext.require().publicId(), request.scope(), tenantId,
				request.name(), request.description(), request.permissions()));
		return ResponseEntity.created(URI.create("/api/v1/admin/roles/" + body.publicId())).body(body);
	}

	@PatchMapping("/roles/{publicId}")
	@RequiresPermission("roles:write")
	@Operation(summary = "Change a custom role",
			description = "Changes the name, the description and/or the permissions of a CUSTOM role; a present field replaces "
					+ "the stored value (the permissions are the whole new set). System roles answer 409. Changing nothing is a "
					+ "no-op. One `ROLE_UPDATE` audit row per change, whatever fields it touches (the trail stores no text, so "
					+ "no before/after diff). The new permissions apply to the very next request of every holder.")
	public RoleResponse update(@Parameter(description = "Public id of the role.") @PathVariable UUID publicId, @Valid @RequestBody UpdateRoleRequest request) {
		if (request.name() == null && request.description() == null && request.permissions() == null) {
			throw new InvalidQueryException("At least one of name, description or permissions is required.");
		}
		return RoleResponse.from(roles.updateRole(PlatformContext.require().publicId(), publicId, request.name(),
				request.description(), request.permissions()));
	}

	@DeleteMapping("/roles/{publicId}")
	@RequiresPermission("roles:write")
	@Operation(summary = "Delete a custom role",
			description = "Deletes a CUSTOM role that nobody holds. This is the only DELETE of the whole API and the single "
					+ "exception to the rule of no deletion: everything else is deactivated, blocked or kept for ever. A system role "
					+ "and a role that is still assigned to users answer 409 (take the role away from its holders first). Writes "
					+ "one `ROLE_DELETE` audit row in the same transaction; the row keeps the public id of the deleted role.")
	@ApiResponse(responseCode = "204", description = "The role was deleted; no body.")
	public ResponseEntity<Void> delete(@Parameter(description = "Public id of the role.") @PathVariable UUID publicId) {
		roles.deleteRole(PlatformContext.require().publicId(), publicId);
		return ResponseEntity.noContent().build();
	}
}
