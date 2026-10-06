package com.kodicia.billing.configurations.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Full replacement body; a null (or absent) field clears the stored value. */
public record PutTenantSettingsRequest(
		@Size(max = 500) @Pattern(regexp = "https://[^\\s/?#]+\\S*", message = "must be an https URL") String webhookUrl,
		@Size(max = 255) @Email @Pattern(regexp = ".*\\S.*", message = "must not be blank") String notificationEmail) {
}
