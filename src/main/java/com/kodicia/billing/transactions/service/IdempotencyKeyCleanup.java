package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.repository.IdempotencyKeyRepository;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Removes idempotency keys (and with them the encrypted tokens) whose retention window has passed. */
@Service
public class IdempotencyKeyCleanup {

	private final IdempotencyKeyRepository keys;
	private final Clock clock;

	public IdempotencyKeyCleanup(IdempotencyKeyRepository keys, Clock clock) {
		this.keys = keys;
		this.clock = clock;
	}

	/** @return how many expired keys were deleted */
	@Transactional
	public int deleteExpired() {
		return keys.deleteExpired(clock.instant());
	}
}
