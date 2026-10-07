package com.kodicia.billing.gateways.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/**
 * Partial update of a tenant gateway: new credentials, a new set of disabled capabilities, or both. At least one is
 * required; credentials, when present, must not be empty.
 */
public record ReplaceCredentialsRequest(
		@Schema(description = "New credentials, replacing the stored ones (write-only, never returned). Optional when "
				+ "`disabledCapabilities` is sent.", requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true) @Size(min = 1) Map<String, Object> credentials,
		@Schema(description = "Optional. The COMPLETE new set of capabilities to switch OFF for this tenant on this gateway "
				+ "(an empty array removes every restriction). Same rules as on creation: names from the closed vocabulary "
				+ "(LINK_PAYMENT, DIRECT_CHARGE, STATUS_QUERY, EXTERNAL_NOTIFICATION, BANK_CATALOG, REVERSAL, PARTIAL_REFUND, "
				+ "TOKENIZATION, INSTALLMENTS) that the gateway supports; anything else answers 400.", example = "[\"PARTIAL_REFUND\"]", nullable = true) List<String> disabledCapabilities) {

	/** At least one of the two fields must be present. */
	@JsonIgnore
	@Schema(hidden = true)
	@AssertTrue(message = "credentials or disabledCapabilities is required")
	public boolean isChangeRequested() {
		return credentials != null || disabledCapabilities != null;
	}

	/** Never print the credentials. */
	@Override
	public String toString() {
		return "ReplaceCredentialsRequest[]";
	}
}
