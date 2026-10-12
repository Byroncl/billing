package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tenant portal: the roles a user of the caller's tenant may hold. */
@Tag(name = "Users", description = "Manage the users of the tenant and their roles.")
@RestController
@RequestMapping("/api/v1/tenant/roles")
public class TenantRolesController {

	private final TenantUserManagement management;

	public TenantRolesController(TenantUserManagement management) {
		this.management = management;
	}

	@RequiresPermission("roles:read")
	@GetMapping
	@Operation(summary = "List the roles users of the tenant may hold", description = "The global system roles (`OWNER`, `ADMIN`, "
			+ "`FINANCE`, `VIEWER`) and the custom roles of the caller's own tenant, with their permission codes. Another tenant's "
			+ "custom roles never appear. Not paginated.")
	public List<PortalRoleResponse> list() {
		return management.assignableRoles(TenantContext.require());
	}
}
