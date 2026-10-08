package com.kodicia.billing.ops;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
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
 * Merchant API (X-API-Key): what happened to the webhooks of the tenant's own transactions, and a request to send one again.
 * A transaction of another tenant is as unknown as a missing one (404). Nothing here ever shows a URL, a body, a secret or an
 * internal id. Merchant redeliveries are not staff actions: they leave no audit row, only the attempts in the delivery log.
 */
@Tag(name = "Webhook deliveries", description = "See what happened to the webhook of a transaction and ask for it to be delivered again.")
@RestController
@RequestMapping("/api/v1/merchant/transactions/{publicId}/webhooks")
public class MerchantWebhookController {

	private static final String TRANSACTION_ID = "Public id of the transaction.";

	private final WebhookRedeliveryService service;

	public MerchantWebhookController(WebhookRedeliveryService service) {
		this.service = service;
	}

	@GetMapping
	@Operation(summary = "List the webhook delivery attempts of a transaction", description = "Requires the `transactions:read` scope. "
			+ "Every attempt to deliver the signed webhook of the transaction, oldest first (the most recent 200 at most): "
			+ "`attemptNo` (a redelivery continues the count), `eventType`, `outcome` (`OK`, `HTTP_ERROR`, `TIMEOUT`, "
			+ "`CONNECTION_ERROR`, `BLOCKED_ADDRESS` when the configured URL resolves to a private or reserved address, "
			+ "`SKIPPED_NO_URL`, `SKIPPED_NO_SECRET`, `SECRET_UNAVAILABLE`), `httpStatus` (only when your server answered), "
			+ "`durationMs`, `occurredAt` and the `eventId` that is sent as the `Kodicia-Event-Id` header. The list is empty "
			+ "while no attempt was made (for example a transaction that is not final yet). The URL, headers, body and signature "
			+ "are never part of the answer. Another tenant's transaction is a 404.")
	public WebhookAttemptsResponse attempts(@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		return WebhookAttemptsResponse.from(service.deliveries(tenantId, publicId));
	}

	@PostMapping("/redeliver")
	@ResponseStatus(HttpStatus.ACCEPTED)
	@Operation(summary = "Deliver the webhook of a transaction again", description = "Requires the `webhooks:write` scope, which is "
			+ "never granted to existing keys: add it to the key that should be allowed to do this. Asks for the webhook of a "
			+ "transaction that already has a final status to be sent again. Allowed only when the previous delivery finished "
			+ "(its job is DONE or DEAD): while the delivery is still being attempted, the answer is 409. The SAME event is sent "
			+ "(the same `Kodicia-Event-Id`, so you can deduplicate) with a new timestamp and signature, and the request carries "
			+ "the extra header `Kodicia-Redelivery: true`, which is sent whenever the delivery log already shows an earlier "
			+ "attempt of the event (this includes an automatic retry after a failed attempt). The request is queued and the "
			+ "answer is 202: poll the delivery attempts for the result. At most 5 redeliveries per transaction are accepted in "
			+ "any 24 hours (409 with a fixed text). Every refusal is a 409 with one fixed sentence: the transaction has no "
			+ "final status yet, the webhook is still being delivered, there is no webhook that can be sent again (it was "
			+ "skipped or canceled), or the limit is used up. Another tenant's transaction is a 404.")
	@ApiResponse(responseCode = "409", description = "The transaction has no final status yet, the webhook is still being delivered, "
			+ "there is no delivery that can be sent again, or the limit of 5 redeliveries per transaction in 24 hours is used "
			+ "up (one fixed sentence each). Nothing changed.")
	public WebhookRedeliveryResponse redeliver(@Parameter(description = TRANSACTION_ID) @PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.WEBHOOKS_WRITE).tenantId();
		WebhookRedeliveryService.Redelivery result = service.redeliverForTenant(tenantId, publicId);
		if (!result.ok()) {
			throw OpsConflictException.refused(AdminAction.WEBHOOK_REDELIVER, result.result());
		}
		return WebhookRedeliveryResponse.from(result);
	}
}
