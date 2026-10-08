package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.roles.AuthenticatedOnly;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant portal (tenant bearer token): the caller's own profile. The one portal endpoint that needs authentication only: it
 * is declared with {@link AuthenticatedOnly}, never left unannotated (an unannotated portal handler is denied by default).
 */
@Tag(name = "Profile", description = "The authenticated tenant user.")
@RestController
@RequestMapping("/api/v1/tenant")
public class TenantMeController {

	private final TenantProfileService profiles;

	public TenantMeController(TenantProfileService profiles) {
		this.profiles = profiles;
	}

	@AuthenticatedOnly
	@GetMapping("/me")
	@Operation(summary = "Who am I", description = "The profile of the authenticated tenant user (no password hash, no internal "
			+ "id), its tenant (public id and name), the names of its roles and the codes of the TENANT permissions they grant. "
			+ "Any authenticated tenant user may call it, with no role at all: it is how a client learns what the user may do. "
			+ "The permissions are read on every request, so a role change shows on the next call with the same token.")
	public TenantMeResponse me() {
		return profiles.me(TenantContext.require());
	}
}
