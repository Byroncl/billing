package com.kodicia.billing.transactions.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.MerchantContext;
import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.dto.TransactionEventResponse;
import com.kodicia.billing.transactions.dto.TransactionEventsResponse;
import com.kodicia.billing.transactions.dto.TransactionPageRequests;
import com.kodicia.billing.transactions.dto.TransactionResponse;
import com.kodicia.billing.transactions.service.RefundQueries;
import com.kodicia.billing.transactions.usecase.GetTransaction;
import com.kodicia.billing.transactions.usecase.GetTransactionEvents;
import com.kodicia.billing.transactions.usecase.ListTransactions;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Merchant API (X-API-Key): read-only; a transaction of another tenant is a 404. */
@Tag(name = "Transactions", description = "Read-only access to the tenant's transactions.")
@RestController
@RequestMapping("/api/v1/merchant/transactions")
public class MerchantTransactionController {

	private final GetTransaction getTransaction;
	private final ListTransactions listTransactions;
	private final GetTransactionEvents getTransactionEvents;
	private final RefundQueries refundQueries;

	public MerchantTransactionController(GetTransaction getTransaction, ListTransactions listTransactions,
			GetTransactionEvents getTransactionEvents, RefundQueries refundQueries) {
		this.refundQueries = refundQueries;
		this.getTransactionEvents = getTransactionEvents;
		this.getTransaction = getTransaction;
		this.listTransactions = listTransactions;
	}

	@GetMapping("/{publicId}")
	@Operation(summary = "Get a transaction")
	public TransactionResponse get(@PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		var detail = getTransaction.execute(tenantId, publicId);
		return TransactionResponse.from(detail, refundQueries.figures(detail.transaction()));
	}

	@GetMapping("/{publicId}/events")
	@Operation(summary = "Get the status timeline of a transaction", description = "Requires the `transactions:read` scope. "
			+ "Every status change of the transaction, oldest first (ordered by `occurredAt`, then by the order they were "
			+ "recorded), each with `fromStatus` (null for the creation), `toStatus`, `eventType`, `reasonCode` (why, when there "
			+ "is a fixed reason), `source` (what recorded it), `providerStatus` (the provider's own short code, when given) and "
			+ "`occurredAt`. Only fixed codes: never links, secrets or provider free text. The refund events (`REFUND_REQUESTED`, `REFUND_COMPLETED`, "
			+ "`REFUND_FAILED`) appear in the timeline too, with the transaction status unchanged (`fromStatus` equals `toStatus`), "
			+ "so a transaction can have more than four events; the answer is not paginated. Another tenant's transaction is a 404.")
	public TransactionEventsResponse events(
			@Parameter(description = "Public id of the transaction.") @PathVariable UUID publicId) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		var timeline = getTransactionEvents.execute(tenantId, publicId);
		return new TransactionEventsResponse(timeline.transactionPublicId(),
				timeline.events().stream().map(TransactionEventResponse::from).toList());
	}

	@GetMapping
	@Operation(summary = "List transactions", description = "Paginated list of the tenant's transactions. The `status` filter "
			+ "accepts every status: in flight `PENDING`, `QUEUED`, `AWAITING_PAYMENT`; final `APPROVED`, `DECLINED`, `CANCELED`, "
			+ "`EXPIRED`, `FAILED`.")
	public PageResponse<TransactionResponse> list(
			@Parameter(description = "Filter by status; any of PENDING, QUEUED, AWAITING_PAYMENT, APPROVED, DECLINED, CANCELED, EXPIRED, FAILED.")
			@RequestParam(required = false) TransactionStatus status,
			@RequestParam(required = false) String externalId, @RequestParam(required = false) String gatewayCode,
			@RequestParam(required = false) Instant createdFrom, @RequestParam(required = false) Instant createdTo,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + TransactionPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = TransactionPageRequests.DEFAULT_SORT) String sort) {
		Long tenantId = MerchantContext.requireScope(ApiKeyScope.TRANSACTIONS_READ).tenantId();
		var result = listTransactions.execute(tenantId,
				new TransactionFilter(status, externalId, gatewayCode, createdFrom, createdTo),
				TransactionPageRequests.of(page, size, sort));
		var figures = refundQueries.figures(result.getContent().stream().map(d -> d.transaction()).toList());
		return PageResponse.from(result, result.getContent().stream()
				.map(d -> TransactionResponse.from(d, figures.get(d.transaction().getId()))).toList());
	}
}
