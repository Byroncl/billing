package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.ReadOnlyCapabilitiesException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * {@code capabilities} and {@code capabilitiesSyncedAt} are declared here ONLY so that a body carrying them is detected
 * (every other unknown property is ignored, as everywhere in this API) and answered with 400: they are read-only, the
 * adapter in code is the source of truth. They are hidden from the documentation of the body.
 */
public record CreateGatewayRequest(
		@NotBlank @Size(max = 50) @Pattern(regexp = "[A-Z0-9_]*", message = "must contain only A-Z, 0-9 and _") String code,
		@NotBlank @Size(max = 100) String name,
		@Size(max = 500) String description,
		@Schema(hidden = true) JsonNode capabilities,
		@Schema(hidden = true) JsonNode capabilitiesSyncedAt) {

	/** @throws ReadOnlyCapabilitiesException when the body tried to set a read-only capability field */
	public void rejectReadOnlyFields() {
		if (capabilities != null || capabilitiesSyncedAt != null) {
			throw new ReadOnlyCapabilitiesException();
		}
	}
}
