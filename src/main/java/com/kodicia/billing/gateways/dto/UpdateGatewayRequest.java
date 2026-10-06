package com.kodicia.billing.gateways.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Partial update: only non-null fields are applied. The code is immutable and not accepted. */
public record UpdateGatewayRequest(
		@Size(max = 100) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String name,
		@Size(max = 500) String description) {
}
