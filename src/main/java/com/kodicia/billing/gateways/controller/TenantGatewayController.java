package com.kodicia.billing.gateways.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.gateways.dto.CreateTenantGatewayRequest;
import com.kodicia.billing.gateways.dto.GatewayPageRequests;
import com.kodicia.billing.gateways.dto.ReplaceCredentialsRequest;
import com.kodicia.billing.gateways.dto.TenantGatewayFilter;
import com.kodicia.billing.gateways.dto.TenantGatewayResponse;
import com.kodicia.billing.gateways.usecase.CreateTenantGateway;
import com.kodicia.billing.gateways.usecase.DisableTenantGateway;
import com.kodicia.billing.gateways.usecase.EnableTenantGateway;
import com.kodicia.billing.gateways.usecase.GetTenantGateway;
import com.kodicia.billing.gateways.usecase.ListTenantGateways;
import com.kodicia.billing.gateways.usecase.ReplaceTenantGatewayCredentials;
import com.kodicia.billing.shared.PageResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Per-tenant gateway enablement. Credentials are write-only; there is no DELETE (disabling is a flag). */
@Tag(name = "Tenant gateways", description = "Gateways configured for a tenant, with write-only credentials.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/gateways")
public class TenantGatewayController {

	private final CreateTenantGateway createTenantGateway;
	private final GetTenantGateway getTenantGateway;
	private final ListTenantGateways listTenantGateways;
	private final ReplaceTenantGatewayCredentials replaceCredentials;
	private final EnableTenantGateway enableTenantGateway;
	private final DisableTenantGateway disableTenantGateway;

	public TenantGatewayController(CreateTenantGateway createTenantGateway, GetTenantGateway getTenantGateway,
			ListTenantGateways listTenantGateways, ReplaceTenantGatewayCredentials replaceCredentials,
			EnableTenantGateway enableTenantGateway, DisableTenantGateway disableTenantGateway) {
		this.createTenantGateway = createTenantGateway;
		this.getTenantGateway = getTenantGateway;
		this.listTenantGateways = listTenantGateways;
		this.replaceCredentials = replaceCredentials;
		this.enableTenantGateway = enableTenantGateway;
		this.disableTenantGateway = disableTenantGateway;
	}

	@PostMapping
	@Operation(summary = "Configure a gateway for a tenant")
	public ResponseEntity<TenantGatewayResponse> create(@PathVariable UUID tenantPublicId,
			@Valid @RequestBody CreateTenantGatewayRequest request) {
		TenantGatewayResponse body = TenantGatewayResponse.from(tenantPublicId,
				createTenantGateway.execute(tenantPublicId, request.gatewayPublicId(), request.credentials()));
		return ResponseEntity
				.created(URI.create("/api/v1/tenants/" + tenantPublicId + "/gateways/" + body.publicId()))
				.body(body);
	}

	@GetMapping("/{publicId}")
	@Operation(summary = "Get a tenant gateway")
	public TenantGatewayResponse get(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return TenantGatewayResponse.from(tenantPublicId, getTenantGateway.execute(tenantPublicId, publicId));
	}

	@GetMapping
	@Operation(summary = "List a tenant's gateways")
	public PageResponse<TenantGatewayResponse> list(@PathVariable UUID tenantPublicId,
			@RequestParam(required = false) Boolean enabled, @RequestParam(required = false) String gatewayCode,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + GatewayPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = GatewayPageRequests.DEFAULT_SORT) String sort) {
		var result = listTenantGateways.execute(tenantPublicId, new TenantGatewayFilter(enabled, gatewayCode),
				GatewayPageRequests.tenant(page, size, sort));
		return PageResponse.from(result,
				result.getContent().stream().map(t -> TenantGatewayResponse.from(tenantPublicId, t)).toList());
	}

	@PatchMapping("/{publicId}")
	@Operation(summary = "Replace a tenant gateway's credentials")
	public TenantGatewayResponse replaceCredentials(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId,
			@Valid @RequestBody ReplaceCredentialsRequest request) {
		return TenantGatewayResponse.from(tenantPublicId,
				replaceCredentials.execute(tenantPublicId, publicId, request.credentials()));
	}

	@PostMapping("/{publicId}/enable")
	@Operation(summary = "Enable a tenant gateway")
	public TenantGatewayResponse enable(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return TenantGatewayResponse.from(tenantPublicId, enableTenantGateway.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/disable")
	@Operation(summary = "Disable a tenant gateway")
	public TenantGatewayResponse disable(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return TenantGatewayResponse.from(tenantPublicId, disableTenantGateway.execute(tenantPublicId, publicId));
	}
}
