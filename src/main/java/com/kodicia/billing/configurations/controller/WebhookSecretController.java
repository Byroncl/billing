package com.kodicia.billing.configurations.controller;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.configurations.dto.WebhookSecretResponse;
import com.kodicia.billing.configurations.usecase.RotateWebhookSecret;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Generates or rotates the webhook signing secret and reveals it once (never cacheable, never returned again). */
@Tag(name = "Webhook secret", description = "Signing secret for the tenant's webhooks.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/settings/webhook-secret")
public class WebhookSecretController {

	private final RotateWebhookSecret rotate;

	public WebhookSecretController(RotateWebhookSecret rotate) {
		this.rotate = rotate;
	}

	@PostMapping
	@RequiresPermission("settings:write")
	@Operation(summary = "Generate or rotate the webhook signing secret (returned only once)")
	public ResponseEntity<WebhookSecretResponse> generate(@PathVariable UUID tenantPublicId) {
		RotateWebhookSecret.Generated generated = rotate.execute(tenantPublicId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new WebhookSecretResponse(generated.secret(), generated.createdAt()));
	}
}
