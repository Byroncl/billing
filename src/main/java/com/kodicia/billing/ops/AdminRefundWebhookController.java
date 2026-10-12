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
 * delivery attempts of any tenant's refund and the audited redelivery. Staff only, like the refund webhook log itself.
 */
@Tag(name = "Admin ops: webhooks", description = "Webhook delivery attempts of any transaction or refund and the audited redelivery.")
@RestController
@RequestMapping("/api/v1/admin/refunds/{publicId}/webhooks")
public class AdminRefundWebhookController {

	private static final String REFUND_ID = "Public id of the refund (any tenant).";

	private final RefundWebhookRedeliveryService service;

	public AdminRefundWebhookController(RefundWebhookRedeliveryService service) {
		this.service = service;
	}

	@GetMapping
	@RequiresPermission("ops:read")
	@Operation(summary = "List the webhook delivery attempts of a refund", description = "Every attempt to deliver the signed "
			+ "`refund.completed` / `refund.failed` webhook of the refund of any tenant, oldest first (the most recent 200 at "
			+ "most): `attemptNo`, `eventType`, `outcome`, `httpStatus` (only when the receiver answered), `durationMs`, "
			+ "`occurredAt` and the `eventId`. Never the URL, headers, body, signature or secret. Unknown refund: 404.")
	public RefundWebhookAttemptsResponse attempts(@Parameter(description = REFUND_ID) @PathVariable UUID publicId) {
		return RefundWebhookAttemptsResponse.from(service.deliveries(publicId));
	}

	@PostMapping("/redeliver")
	@ResponseStatus(HttpStatus.ACCEPTED)
	@RequiresPermission("ops:write")
	@Operation(summary = "Deliver the webhook of a refund again", description = "Same rules as the transaction call: the refund's "
			+ "webhook job must be DONE or DEAD (409 while it is PENDING or PROCESSING, or when the refund has no webhook that can "
			+ "be sent again: not final yet, or skipped). The SAME event (same `Kodicia-Event-Id`) is sent with a new timestamp "
			+ "and signature and the extra header `Kodicia-Redelivery: true` (sent whenever the delivery log already shows an "
			+ "earlier attempt). At most 5 redeliveries per refund in any 24 hours (409). Every request, allowed or refused, writes "
			+ "one audit row (action `WEBHOOK_REDELIVER`, target type REFUND, result code `OK`, `JOB_IN_FLIGHT`, "
			+ "`STATE_NOT_ALLOWED` or `RATE_LIMITED`) in the same database transaction as the effect. If a worker claims the "
			+ "job at the same moment the answer is 409 and nothing is recorded. Unknown refund: 404 (nothing is audited).")
	public RefundWebhookRedeliveryResponse redeliver(@Parameter(description = REFUND_ID) @PathVariable UUID publicId) {
		RefundWebhookRedeliveryService.Redelivery result = service.redeliverByStaff(PlatformContext.require().publicId(), publicId);
		if (!result.ok()) {
			throw OpsConflictException.refundRedeliveryRefused(result.result());
		}
		return RefundWebhookRedeliveryResponse.from(result);
	}
}
