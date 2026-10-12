package com.kodicia.billing.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V32 (the refund webhook delivery log) applied on top of V30. Proves: the table does not exist before, has exactly the closed
 * list of columns after (no column for a URL, header, body, signature or secret), and the foreign key to refunds is
 * enforced (the CHECKs are exercised against real refunds in the Spring tests). A throwaway
 * database per run, no Spring context. Subclasses choose the database.
 */
public abstract class RefundWebhookDeliveriesV32MigrationTest {

	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	private List<String> columns(JdbcTemplate jdbc) {
		return jdbc.queryForList("select column_name from information_schema.columns where table_name = 'refund_webhook_deliveries'",
				String.class).stream().map(String::toLowerCase).toList();
	}

	@Test
	void createsTheClosedTableWithItsForeignKeyAndChecks() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) {
		flyway(ds, "30").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(columns(jdbc)).isEmpty();

		flyway(ds, "32").migrate();

		assertThat(columns(jdbc)).containsExactlyInAnyOrder("id", "refund_id", "event_id", "event_type", "attempt_no", "outcome",
				"http_status", "duration_ms", "occurred_at");
		String insert = "insert into refund_webhook_deliveries (refund_id, event_id, event_type, attempt_no, outcome, http_status, "
				+ "duration_ms, occurred_at) values (?, ?, ?, ?, ?, ?, 5, now())";
		// the foreign key: a refund that does not exist cannot have attempts
		assertThatThrownBy(() -> jdbc.update(insert, 999_999L, UUID.randomUUID(), "refund.completed", 1, "OK", 200))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(jdbc.queryForObject("select count(*) from refund_webhook_deliveries", Integer.class)).isZero();
		// the existing transaction log is untouched
		assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name = 'webhook_deliveries' "
				+ "and column_name = 'transaction_id' and is_nullable = 'NO'", Integer.class)).isEqualTo(1);
	}
}
