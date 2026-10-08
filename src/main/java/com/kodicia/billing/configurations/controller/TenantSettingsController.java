package com.kodicia.billing.configurations.controller;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.configurations.dto.PutTenantSettingsRequest;
import com.kodicia.billing.configurations.dto.TenantSettingsResponse;
import com.kodicia.billing.configurations.usecase.GetTenantSettings;
import com.kodicia.billing.configurations.usecase.PutTenantSettings;
import jakarta.validation.Valid;
import java.util.Optional;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tenant settings: GET (all-null defaults when none stored) and PUT (upsert). No DELETE/POST/PATCH. */
@Tag(name = "Tenant settings", description = "Per-tenant settings such as webhook URL and allowed origins.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/settings")
public class TenantSettingsController {

	private final GetTenantSettings getSettings;
	private final PutTenantSettings putSettings;

	public TenantSettingsController(GetTenantSettings getSettings, PutTenantSettings putSettings) {
		this.getSettings = getSettings;
		this.putSettings = putSettings;
	}

	@GetMapping
	@RequiresPermission("settings:read")
	@Operation(summary = "Get a tenant's settings")
	public TenantSettingsResponse get(@PathVariable UUID tenantPublicId) {
		return TenantSettingsResponse.from(tenantPublicId, getSettings.execute(tenantPublicId));
	}

	@PutMapping
	@RequiresPermission("settings:write")
	@Operation(summary = "Replace a tenant's settings")
	public TenantSettingsResponse put(@PathVariable UUID tenantPublicId,
			@Valid @RequestBody PutTenantSettingsRequest request) {
		return TenantSettingsResponse.from(tenantPublicId,
				Optional.of(putSettings.execute(tenantPublicId, request.webhookUrl(), request.notificationEmail(),
						request.allowedOrigins())));
	}
}
