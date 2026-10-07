package com.kodicia.billing.gateways.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "The gateways the tenant can use.")
public record MerchantGatewaysResponse(
		@Schema(description = "Enabled gateways of the tenant that are active in the catalog, ordered by code.") List<MerchantGatewayResponse> gateways) {
}
