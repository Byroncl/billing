package com.kodicia.billing.transactions.service;

import com.kodicia.billing.crypto.JdbcEncryptedColumn;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@code idempotency_keys.token_encrypted} (VARCHAR 512, no version column: rows are immutable and live at most the
 * idempotency TTL, so replacement is a compare-and-set on the old ciphertext); written by
 * {@link IdempotentCheckoutSessions}.
 */
@Component
public class IdempotencyTokenColumn extends JdbcEncryptedColumn {

	public IdempotencyTokenColumn(JdbcTemplate jdbc) {
		super(jdbc, "idempotency_keys", "id", "token_encrypted", false, Set.of(IdempotentCheckoutSessions.class));
	}
}
