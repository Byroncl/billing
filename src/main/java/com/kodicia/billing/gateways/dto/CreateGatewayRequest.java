package com.kodicia.billing.gateways.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateGatewayRequest(
		@NotBlank @Size(max = 50) @Pattern(regexp = "[A-Z0-9_]*", message = "must contain only A-Z, 0-9 and _") String code,
		@NotBlank @Size(max = 100) String name,
		@Size(max = 500) String description) {
}
