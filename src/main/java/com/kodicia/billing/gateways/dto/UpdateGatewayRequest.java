package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.ReadOnlyCapabilitiesException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * Partial update: only non-null fields are applied. The code is immutable and not accepted. {@code capabilities} and
 * {@code capabilitiesSyncedAt} are read-only: they are declared only so a body carrying them is answered with 400.
 */
public record UpdateGatewayRequest(
		@Size(max = 100) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String name,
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
