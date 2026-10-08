package com.kodicia.billing.configurations.controller;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.configurations.dto.PutTenantLimitsRequest;
import com.kodicia.billing.configurations.dto.TenantLimitsResponse;
import com.kodicia.billing.configurations.usecase.GetTenantLimits;
import com.kodicia.billing.configurations.usecase.PutTenantLimits;
import jakarta.validation.Valid;
import java.util.Optional;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tenant limits (USD): GET (all-null defaults when none stored) and PUT (upsert). No DELETE/POST/PATCH. */
@Tag(name = "Tenant limits", description = "Per-tenant payment limits.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/limits")
public class TenantLimitsController {

	private final GetTenantLimits getLimits;
	private final PutTenantLimits putLimits;

	public TenantLimitsController(GetTenantLimits getLimits, PutTenantLimits putLimits) {
		this.getLimits = getLimits;
		this.putLimits = putLimits;
	}

	@GetMapping
	@RequiresPermission("limits:read")
	@Operation(summary = "Get a tenant's limits")
	public TenantLimitsResponse get(@PathVariable UUID tenantPublicId) {
		return TenantLimitsResponse.from(tenantPublicId, getLimits.execute(tenantPublicId));
	}

	@PutMapping
	@RequiresPermission("limits:write")
	@Operation(summary = "Replace a tenant's limits")
	public TenantLimitsResponse put(@PathVariable UUID tenantPublicId,
			@Valid @RequestBody PutTenantLimitsRequest request) {
		return TenantLimitsResponse.from(tenantPublicId, Optional.of(putLimits.execute(tenantPublicId,
				request.maxTransactionAmount(), request.countLimit(),
				request.monthlyTransactionAmountLimit())));
	}
}
