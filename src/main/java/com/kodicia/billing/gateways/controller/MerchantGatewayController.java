package com.kodicia.billing.gateways.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import com.kodicia.billing.gateways.dto.MerchantGatewayResponse;
import com.kodicia.billing.gateways.dto.MerchantGatewaysResponse;
import com.kodicia.billing.gateways.usecase.ListMerchantGateways;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Merchant API (X-API-Key): the tenant always comes from the authenticated key. */
@Tag(name = "Merchant gateways", description = "The payment gateways a tenant can use and what each one can do.")
@RestController
@RequestMapping("/api/v1/merchant/gateways")
public class MerchantGatewayController {

	private final ListMerchantGateways listMerchantGateways;

	public MerchantGatewayController(ListMerchantGateways listMerchantGateways) {
		this.listMerchantGateways = listMerchantGateways;
	}

	@GetMapping
	@Operation(summary = "List the gateways available to the tenant",
			description = "Requires the `gateways:read` scope. Lists the tenant's gateways that are enabled for it and active, "
					+ "ordered by `code`, each with its `effectiveCapabilities`: what the gateway can do for THIS tenant, i.e. "
					+ "the capabilities its adapter declares (link payment, status query, bank catalog, reversal, ...) minus the "
					+ "ones disabled for the tenant, with their parameters (limits, currencies, amount range). Use it to adapt "
					+ "your checkout to the gateway. `effectiveCapabilities` is `null` for a gateway that declares none "
					+ "(unknown). Nothing about credentials or internal ids is ever returned, and a tenant only ever sees its "
					+ "own gateways.")
	public MerchantGatewaysResponse list() {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.GATEWAYS_READ).tenantId();
		return new MerchantGatewaysResponse(
				listMerchantGateways.execute(tenantId).stream().map(MerchantGatewayResponse::from).toList());
	}
}
