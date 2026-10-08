package com.kodicia.billing.ops;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin API (platform bearer token, enforced by the platform filter for the whole {@code /api/v1/admin} prefix): the webhook
 * delivery attempts of any tenant's transaction and the audited redelivery.
 */
@Tag(name = "Admin ops: webhooks", description = "Webhook delivery attempts of any transaction and the audited redelivery.")
@RestController
@RequestMapping("/api/v1/admin/transactions/{publicId}/webhooks")
public class AdminWebhookController {

	private static final String TRANSACTION_ID = "Public id of the transaction (any tenant).";

	private final WebhookRedeliveryService service;

	public AdminWebhookController(WebhookRedeliveryService service) {
		this.service = service;
	}

	@GetMapping
	@RequiresPermission("ops:read")
	@Operation(summary = "List the webhook delivery attempts of a transaction", description = "Every attempt to deliver the signed "
			+ "webhook of the transaction of any tenant, oldest first (the most recent 200 at most): `attemptNo`, `eventType`, "
			+ "`outcome`, `httpStatus` (only when the receiver answered), `durationMs`, `occurredAt` and the `eventId`. Never the "
			+ "URL, headers, body, signature or secret. Unknown transaction: 404.")
	public WebhookAttemptsResponse attempts(@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId) {
		return WebhookAttemptsResponse.from(service.deliveries(null, publicId));
	}

	@PostMapping("/redeliver")
	@ResponseStatus(HttpStatus.ACCEPTED)
	@RequiresPermission("ops:write")
	@Operation(summary = "Deliver the webhook of a transaction again", description = "Same rules as the merchant call, for any "
			+ "tenant: the transaction must have a final status and its webhook job must be DONE or DEAD (409 while it is "
			+ "PENDING or PROCESSING, or when it was skipped or canceled). The SAME event (same `Kodicia-Event-Id`) is sent with "
			+ "a new timestamp and signature and the extra header `Kodicia-Redelivery: true` (sent whenever the delivery log "
			+ "already shows an earlier attempt). At most 5 redeliveries per transaction in any 24 hours, merchant and staff "
			+ "together (409). Every attempt, allowed or refused, writes one audit row (action `WEBHOOK_REDELIVER`, target type "
			+ "TRANSACTION, result code `OK`, `TRANSACTION_NOT_FINAL`, `JOB_IN_FLIGHT`, `STATE_NOT_ALLOWED` or `RATE_LIMITED`) in "
			+ "the same database transaction as the effect; see the audit endpoint. If a worker claims the job at the same "
			+ "moment the answer is 409 and nothing is recorded. Unknown transaction: 404 (nothing is audited).")
	public WebhookRedeliveryResponse redeliver(@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId) {
		WebhookRedeliveryService.Redelivery result = service.redeliverByStaff(PlatformContext.require().publicId(), publicId);
		if (!result.ok()) {
			throw OpsConflictException.refused(AdminAction.WEBHOOK_REDELIVER, result.result());
		}
		return WebhookRedeliveryResponse.from(result);
	}
}
