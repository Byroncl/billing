package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** API view of a capability document: the same shape in the catalog, the tenant view and the merchant list. */
@Schema(description = "What a payment gateway can do. Declared by the gateway adapter in code and mirrored at startup; "
		+ "it can never claim something the code cannot do.")
public record GatewayCapabilitiesView(
		@Schema(description = "Schema version of this document.", example = "1") int version,
		@Schema(description = "The supported capabilities, each with its optional parameters. Capability names: LINK_PAYMENT, "
				+ "DIRECT_CHARGE, STATUS_QUERY, EXTERNAL_NOTIFICATION, BANK_CATALOG, REVERSAL, PARTIAL_REFUND, TOKENIZATION, "
				+ "INSTALLMENTS (a name that is absent is not supported). Parameters: STATUS_QUERY {maxPerMinute}; "
				+ "LINK_PAYMENT {linksPerMinute, ttlHoursMin, ttlHoursMax}; REVERSAL {partial, sameDayOnly, cutoffLocalTime, "
				+ "zone}; the others have none. A count of 0 means unlimited.",
				example = "{\"LINK_PAYMENT\":{\"linksPerMinute\":25,\"ttlHoursMin\":1,\"ttlHoursMax\":24},\"STATUS_QUERY\":{\"maxPerMinute\":25}}") Map<String, Map<String, Object>> supported,
		@Schema(description = "ISO 4217 currency codes the gateway handles.", example = "[\"USD\"]") List<String> currencies,
		@Schema(description = "Smallest payable amount; null when the provider declares none.", example = "0.01", nullable = true) BigDecimal minAmount,
		@Schema(description = "Largest payable amount; null when the provider declares none.", example = "5000.00", nullable = true) BigDecimal maxAmount) {

	/** The view of a document, or null when there is none (the gateway has no adapter: capabilities unknown). */
	public static GatewayCapabilitiesView from(GatewayCapabilities capabilities) {
		if (capabilities == null) {
			return null;
		}
		Map<String, Map<String, Object>> supported = new LinkedHashMap<>();
		capabilities.supported().forEach((capability, params) -> supported.put(capability.name(), params));
		return new GatewayCapabilitiesView(capabilities.version(), supported, List.copyOf(capabilities.currencies()),
				capabilities.minAmount(), capabilities.maxAmount());
	}
}
