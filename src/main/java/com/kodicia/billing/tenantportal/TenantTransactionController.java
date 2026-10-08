package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.TransactionEventResponse;
import com.kodicia.billing.transactions.dto.TransactionEventsResponse;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.dto.TransactionPageRequests;
import com.kodicia.billing.transactions.dto.TransactionResponse;
import com.kodicia.billing.transactions.service.RefundQueries;
import com.kodicia.billing.transactions.usecase.GetTransaction;
import com.kodicia.billing.transactions.usecase.GetTransactionEvents;
import com.kodicia.billing.transactions.usecase.ListTransactions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant portal (tenant bearer token, TENANT permission {@code transactions:read}): the SAME views as the merchant API,
 * through the same use cases and the same response types, so a portal answer can never show more than a merchant one. EVERY
 * query is scoped to {@code TenantContext.require().tenantId()}, the tenant of the live user row: no handler takes a tenant id
 * from the path, a query parameter or a body, and another tenant's transaction is a 404 with the body of a missing one.
 */
@Tag(name = "Transactions", description = "Read-only access to the tenant's transactions.")
@RestController
@RequestMapping("/api/v1/tenant/transactions")
public class TenantTransactionController {

	private final GetTransaction getTransaction;
	private final ListTransactions listTransactions;
	private final GetTransactionEvents getTransactionEvents;
	private final RefundQueries refundQueries;

	public TenantTransactionController(GetTransaction getTransaction, ListTransactions listTransactions,
			GetTransactionEvents getTransactionEvents, RefundQueries refundQueries) {
		this.getTransaction = getTransaction;
		this.listTransactions = listTransactions;
		this.getTransactionEvents = getTransactionEvents;
		this.refundQueries = refundQueries;
	}

	@RequiresPermission("transactions:read")
	@GetMapping("/{publicId}")
	@Operation(summary = "Get a transaction", description = "A transaction of the caller's own tenant. Another tenant's "
			+ "transaction answers 404, exactly like one that does not exist.")
	public TransactionResponse get(@Parameter(description = "Public id of the transaction.") @PathVariable UUID publicId) {
		Long tenantId = TenantContext.require().tenantId();
		var detail = getTransaction.execute(tenantId, publicId);
		return TransactionResponse.from(detail, refundQueries.figures(detail.transaction()));
	}

	@RequiresPermission("transactions:read")
	@GetMapping("/{publicId}/events")
	@Operation(summary = "Get the status timeline of a transaction", description = "Every status change of the transaction, oldest "
			+ "first (ordered by `occurredAt`, then by the order they were recorded), each with `fromStatus` (null for the "
			+ "creation), `toStatus`, `eventType`, `reasonCode` (why, when there is a fixed reason), `source` (what recorded it), "
			+ "`providerStatus` (the provider's own short code, when given) and `occurredAt`. Only fixed codes: never links, "
			+ "secrets or provider free text. Refund events appear too, with the status unchanged. The answer is not paginated. "
			+ "Another tenant's transaction is a 404.")
	public TransactionEventsResponse events(
			@Parameter(description = "Public id of the transaction.") @PathVariable UUID publicId) {
		Long tenantId = TenantContext.require().tenantId();
		var timeline = getTransactionEvents.execute(tenantId, publicId);
		return new TransactionEventsResponse(timeline.transactionPublicId(),
				timeline.events().stream().map(TransactionEventResponse::from).toList());
	}

	@RequiresPermission("transactions:read")
	@GetMapping
	@Operation(summary = "List transactions", description = "Paginated list of the caller's own tenant's transactions. The `status` "
			+ "filter accepts every status: in flight `PENDING`, `QUEUED`, `AWAITING_PAYMENT`; final `APPROVED`, `DECLINED`, "
			+ "`CANCELED`, `EXPIRED`, `FAILED`. There is no tenant parameter: the tenant is always the caller's.")
	public PageResponse<TransactionResponse> list(
			@Parameter(description = "Filter by status; any of PENDING, QUEUED, AWAITING_PAYMENT, APPROVED, DECLINED, CANCELED, EXPIRED, FAILED.")
			@RequestParam(required = false) TransactionStatus status,
			@RequestParam(required = false) String externalId, @RequestParam(required = false) String gatewayCode,
			@RequestParam(required = false) Instant createdFrom, @RequestParam(required = false) Instant createdTo,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + TransactionPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = TransactionPageRequests.DEFAULT_SORT) String sort) {
		Long tenantId = TenantContext.require().tenantId();
		var result = listTransactions.execute(tenantId,
				new TransactionFilter(status, externalId, gatewayCode, createdFrom, createdTo),
				TransactionPageRequests.of(page, size, sort));
		var figures = refundQueries.figures(result.getContent().stream().map(d -> d.transaction()).toList());
		return PageResponse.from(result, result.getContent().stream()
				.map(d -> TransactionResponse.from(d, figures.get(d.transaction().getId()))).toList());
	}
}
