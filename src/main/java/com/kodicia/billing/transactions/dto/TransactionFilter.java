package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Instant;

/** Optional, combinable (AND) listing filters; {@code createdFrom} and {@code createdTo} are inclusive. */
public record TransactionFilter(TransactionStatus status, String externalId, String gatewayCode,
		Instant createdFrom, Instant createdTo) {
}
