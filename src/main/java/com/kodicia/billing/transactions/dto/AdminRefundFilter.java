package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.shared.PageRequests;
import com.kodicia.billing.transactions.domain.RefundStatus;
import java.time.Instant;
import java.util.Map;
import org.springframework.data.domain.Pageable;

/** The optional filters of the staff refund list (any of them may be null); they combine with AND. */
public record AdminRefundFilter(RefundStatus status, Instant createdFrom, Instant createdTo) {

	/** API sort field to entity property: the whitelist of the staff refund list. */
	private static final Map<String, String> SORTABLE = Map.of("createdAt", "createdAt", "amount", "amount", "status", "status");

	/** Page, size and sort validated against the whitelist (400 on anything else). */
	public static Pageable pageable(int page, int size, String sort) {
		return PageRequests.of(page, size, sort, SORTABLE);
	}
}
