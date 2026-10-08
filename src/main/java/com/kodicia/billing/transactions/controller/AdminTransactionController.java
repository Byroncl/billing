package com.kodicia.billing.transactions.controller;

import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.AdminTransactionDetailResponse;
import com.kodicia.billing.transactions.dto.AdminTransactionResponse;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.dto.TransactionPageRequests;
import com.kodicia.billing.transactions.usecase.GetAdminTransaction;
import com.kodicia.billing.transactions.usecase.ListAdminTransactions;
import com.kodicia.billing.roles.RequiresPermission;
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
 * Admin API (platform bearer token, enforced by the platform filter for the whole {@code /api/v1/admin} prefix): read-only
 * views of the transactions of every tenant, so staff rarely need the provider's own portal. The payment link is never
 * returned, only whether one exists.
 */
@Tag(name = "Admin transactions", description = "Transactions of every tenant and their status timeline (read-only).")
@RestController
@RequestMapping("/api/v1/admin/transactions")
public class AdminTransactionController {

	private final ListAdminTransactions list;
	private final GetAdminTransaction get;

	public AdminTransactionController(ListAdminTransactions list, GetAdminTransaction get) {
		this.list = list;
		this.get = get;
	}

	@GetMapping
	@RequiresPermission("transactions:read")
	@Operation(summary = "List transactions of all tenants", description = "Paginated list of the transactions of every tenant "
			+ "(or of one with `tenantPublicId`; 404 when the tenant does not exist). Each item carries the tenant (`tenantPublicId`, "
			+ "`tenantName`, `tenantSlug`) and the transaction fields, and `hasPaymentLink` says whether a payment link exists: the "
			+ "link itself, the provider client reference and the merchant metadata are never returned. Filters are optional and "
			+ "combine with AND; `createdFrom` and `createdTo` are inclusive ISO-8601 instants. Sort by `createdAt`, `amount` or "
			+ "`status`, `asc` or `desc` (default `createdAt,desc`); size 1 to 100 (default 20). Invalid input answers 400. A page "
			+ "costs a fixed number of database statements whatever the number of tenants.")
	public PageResponse<AdminTransactionResponse> list(
			@Parameter(description = "Restrict to this tenant (its public id). Unknown tenant: 404.")
			@RequestParam(required = false) UUID tenantPublicId,
			@Parameter(description = "Filter by status; any of PENDING, QUEUED, AWAITING_PAYMENT, APPROVED, DECLINED, CANCELED, EXPIRED, FAILED.")
			@RequestParam(required = false) TransactionStatus status,
			@Parameter(description = "Filter by gateway code (exact match).") @RequestParam(required = false) String gatewayCode,
			@Parameter(description = "Filter by the merchant's order reference (exact match).")
			@RequestParam(required = false) String externalId,
			@Parameter(description = "Created at or after this ISO-8601 instant (inclusive).", example = "2026-02-01T05:00:00Z")
			@RequestParam(required = false) Instant createdFrom,
			@Parameter(description = "Created at or before this ISO-8601 instant (inclusive).", example = "2026-03-01T05:00:00Z")
			@RequestParam(required = false) Instant createdTo,
			@Parameter(description = "Zero-based page number.") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to 100.") @RequestParam(defaultValue = "" + TransactionPageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "Sort as `field` or `field,asc|desc`; field is one of createdAt, amount, status.")
			@RequestParam(defaultValue = TransactionPageRequests.DEFAULT_SORT) String sort) {
		var result = list.execute(tenantPublicId,
				new TransactionFilter(status, externalId, gatewayCode, createdFrom, createdTo),
				TransactionPageRequests.of(page, size, sort));
		return PageResponse.from(result, result.getContent().stream().map(AdminTransactionResponse::from).toList());
	}

	@GetMapping("/{publicId}")
	@RequiresPermission("transactions:read")
	@Operation(summary = "Get a transaction of any tenant with its timeline", description = "The same item as the list plus `events`: "
			+ "the status timeline, oldest first, identical to what the merchant sees. Never returns the payment link.")
	public AdminTransactionDetailResponse get(
			@Parameter(description = "Public id of the transaction.") @PathVariable UUID publicId) {
		var detail = get.execute(publicId);
		return AdminTransactionDetailResponse.from(detail.row(), detail.events());
	}
}
