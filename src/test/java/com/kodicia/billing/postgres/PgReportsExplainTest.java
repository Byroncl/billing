package com.kodicia.billing.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionReportRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * EXPLAIN (ANALYZE, BUFFERS) of the report queries on realistic volumes. REPORT ONLY: it prints and stores the plans
 * (target/postgres-explain.txt) and never asserts which index the planner picks, because that is a statistics
 * decision, not a correctness property.
 *
 * <p>Method: the exact SQL Hibernate sends is captured by a statement inspector while the repository methods run in the
 * application context; the statements are then explained in a SEPARATE database of the same container (migrated by
 * Flyway, loaded with generated data, ANALYZEd), so the committed data never touches the shared test database. Every
 * statement is explained twice: with default planner settings, and with {@code enable_seqscan = off} to show whether
 * the V11/V14 indexes CAN serve it when the planner is not allowed to prefer a sequential scan.
 */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.session_factory.statement_inspector="
		+ "com.kodicia.billing.postgres.PgSqlRecorder")
class PgReportsExplainTest extends PgIntegrationTest {

	static final int TENANTS = 400;
	static final int ROWS = 400_000;
	static final Instant MONTH_FROM = Instant.parse("2026-02-01T05:00:00Z");
	static final Instant MONTH_TO = Instant.parse("2026-03-01T05:00:00Z");
	static final Instant DAY_FROM = Instant.parse("2026-02-10T05:00:00Z");
	static final Instant DAY_TO = Instant.parse("2026-02-11T05:00:00Z");

	@Autowired
	TransactionReportRepository reports;
	@Autowired
	TransactionRepository transactionRepository;

	private String lastSqlContaining(String fragment) {
		for (int i = PgSqlRecorder.SQL.size() - 1; i >= 0; i--) {
			if (PgSqlRecorder.SQL.get(i).contains(fragment)) {
				return PgSqlRecorder.SQL.get(i);
			}
		}
		throw new AssertionError("no captured statement containing " + fragment);
	}

	/** Replaces each {@code ?} in order with a literal: instants as timestamptz, numbers as they are. */
	private static String inline(String sql, Object... args) {
		StringBuilder out = new StringBuilder();
		int next = 0;
		for (char c : sql.toCharArray()) {
			if (c == '?') {
				Object a = args[next++];
				out.append(a instanceof Instant ? "'" + a + "'::timestamptz"
						: a instanceof String ? "'" + a + "'" : String.valueOf(a));
			}
			else {
				out.append(c);
			}
		}
		assertThat(next).as("placeholders in %s", sql).isEqualTo(args.length);
		return out.toString();
	}

	@Test
	void explainTheReportQueriesOnRealisticVolumes() throws Exception {
		// 1. Capture the exact SQL of the queries (data of the shared database is irrelevant here).
		Map<String, String> statements = new LinkedHashMap<>();
		PgSqlRecorder.SQL.clear();
		reports.rankTenants(MONTH_FROM, MONTH_TO, 10);
		String rank = lastSqlContaining("group by");
		int rankPlaceholders = (int) rank.chars().filter(c -> c == '?').count();
		statements.put("by-tenant (month)", rankPlaceholders == 3 ? inline(rank, MONTH_FROM, MONTH_TO, 10)
				: inline(rank, MONTH_FROM, MONTH_TO));
		statements.put("by-tenant (one day)", rankPlaceholders == 3 ? inline(rank, DAY_FROM, DAY_TO, 10)
				: inline(rank, DAY_FROM, DAY_TO));
		PgSqlRecorder.SQL.clear();
		reports.limitUsageAtOrAbove(MONTH_FROM, MONTH_TO, 80);
		String alerts = lastSqlContaining("tenant_limits");
		statements.put("limits-alerts (month, threshold 80)", inline(alerts, MONTH_FROM, MONTH_TO));
		PgSqlRecorder.SQL.clear();
		reports.totalsByStatusAllTenants(MONTH_FROM, MONTH_TO);
		statements.put("platform summary (month)", inline(lastSqlContaining("group by"), MONTH_FROM, MONTH_TO));
		PgSqlRecorder.SQL.clear();
		reports.totalsByStatusAllTenants(DAY_FROM, DAY_TO);
		statements.put("platform summary (one day)", inline(lastSqlContaining("group by"), DAY_FROM, DAY_TO));
		PgSqlRecorder.SQL.clear();
		reports.countPendingCreatedBefore(Instant.parse("2026-02-27T00:00:00Z"));
		statements.put("pending older than (stuck charges)",
				inline(lastSqlContaining("count("), Instant.parse("2026-02-27T00:00:00Z")));
		PgSqlRecorder.SQL.clear();
		reports.totalsByStatus(1L, MONTH_FROM, MONTH_TO);
		statements.put("merchant summary (tenant 1, month)", inline(lastSqlContaining("group by"), 1L, MONTH_FROM,
				MONTH_TO));

		PgSqlRecorder.SQL.clear();
		reports.totalsByGatewayAndStatus(1L, MONTH_FROM, MONTH_TO);
		statements.put("merchant by-gateway (tenant 1, month)",
				inline(lastSqlContaining("group by"), 1L, 1L, MONTH_FROM, MONTH_TO));
		PgSqlRecorder.SQL.clear();
		reports.dailyTotals(1L, MONTH_FROM, MONTH_TO, -18000);
		statements.put("merchant timeseries day (tenant 1, month)",
				inline(lastSqlContaining("group by"), 1L, MONTH_FROM, MONTH_TO));
		PgSqlRecorder.SQL.clear();
		transactionRepository.countInWindow(1L, List.of(TransactionStatus.PENDING, TransactionStatus.APPROVED),
				MONTH_FROM, MONTH_TO);
		statements.put("limits enforcer count (tenant 1, PENDING+APPROVED, month)",
				inline(lastSqlContaining("count("), 1L, "PENDING", "APPROVED", MONTH_FROM, MONTH_TO));

		// 2. A separate, migrated, loaded database in the same container.
		PostgreSQLContainer c = PostgresSupport.container();
		String adminUrl = c.getJdbcUrl();
		String explainUrl = adminUrl.replace("/" + c.getDatabaseName(), "/explain_it");
		try (Connection admin = DriverManager.getConnection(adminUrl, c.getUsername(), c.getPassword());
				Statement st = admin.createStatement()) {
			st.execute("drop database if exists explain_it with (force)");
			st.execute("create database explain_it");
		}
		Flyway.configure().dataSource(explainUrl, c.getUsername(), c.getPassword()).load().migrate();

		StringBuilder report = new StringBuilder();
		try (Connection db = DriverManager.getConnection(explainUrl, c.getUsername(), c.getPassword());
				Statement st = db.createStatement()) {
			load(st);
			report.append("Rows: ").append(ROWS).append(" transactions, ").append(TENANTS).append(" tenants, 120 days")
					.append(" ending 2026-02-28; PostgreSQL ").append(scalar(st, "show server_version")).append("\n");
			report.append("transactions rows in month window: ")
					.append(scalar(st, "select count(*) from transactions where created_at >= '" + MONTH_FROM
							+ "' and created_at < '" + MONTH_TO + "'"))
					.append(", in the day window: ")
					.append(scalar(st, "select count(*) from transactions where created_at >= '" + DAY_FROM
							+ "' and created_at < '" + DAY_TO + "'"))
					.append("\n\n");
			for (Map.Entry<String, String> e : statements.entrySet()) {
				for (String mode : List.of("default", "enable_seqscan=off")) {
					st.execute("reset enable_seqscan");
					if (mode.contains("seqscan")) {
						st.execute("set enable_seqscan = off");
					}
					List<String> plan = new ArrayList<>();
					try (ResultSet rs = st.executeQuery("explain (analyze, buffers) " + e.getValue())) {
						while (rs.next()) {
							plan.add(rs.getString(1));
						}
					}
					st.execute("reset enable_seqscan");
					report.append("=== ").append(e.getKey()).append(" [").append(mode).append("]\n");
					report.append("indexes: ").append(indexesIn(plan)).append("\n");
					plan.forEach(l -> report.append(l).append("\n"));
					report.append("\n");
					assertThat(plan).isNotEmpty();
				}
			}
		}
		finally {
			try (Connection admin = DriverManager.getConnection(adminUrl, c.getUsername(), c.getPassword());
					Statement st = admin.createStatement()) {
				st.execute("drop database if exists explain_it with (force)");
			}
		}
		Path out = Path.of("target", "postgres-explain.txt");
		Files.createDirectories(out.getParent());
		Files.writeString(out, report.toString());
		System.out.println(report);
	}

	private static String indexesIn(List<String> plan) {
		Pattern p = Pattern.compile("(Index Only Scan|Index Scan|Bitmap Index Scan)( Backward)? (?:using|on) (\\w+)");
		List<String> found = new ArrayList<>();
		for (String line : plan) {
			Matcher m = p.matcher(line);
			if (m.find()) {
				found.add(m.group(3));
			}
		}
		boolean seq = plan.stream().anyMatch(l -> l.contains("Seq Scan on transactions"));
		return (found.isEmpty() ? "none" : String.join(", ", found)) + (seq ? " | Seq Scan on transactions" : "");
	}

	private static String scalar(Statement st, String sql) throws Exception {
		try (ResultSet rs = st.executeQuery(sql)) {
			rs.next();
			return rs.getString(1);
		}
	}

	/** Deterministic generated data: skewed tenants, 70/15/10/5 statuses, 120 days ending 2026-02-28. */
	private static void load(Statement st) throws Exception {
		st.execute("select setseed(0.42)");
		st.execute("insert into gateways (public_id, code, name, is_active, created_at, updated_at) "
				+ "select gen_random_uuid(), 'GW' || g, 'Gateway ' || g, true, now(), now() from generate_series(1, 5) g");
		st.execute("insert into tenants (public_id, name, slug, email, created_at, updated_at) "
				+ "select gen_random_uuid(), 'Tenant ' || lpad(t::text, 4, '0'), 'tenant-' || t, 't' || t || '@x.com', now(), now() "
				+ "from generate_series(1, " + TENANTS + ") t order by t");
		st.execute("insert into tenant_gateways (public_id, tenant_id, gateway_id, credentials_encrypted, created_at, updated_at) "
				+ "select gen_random_uuid(), t, 1 + (t % 5), 'x', now(), now() from generate_series(1, " + TENANTS
				+ ") t order by t");
		// Half of the tenants have limits; some only one of the two limits.
		st.execute("insert into tenant_limits (public_id, tenant_id, monthly_transaction_count_limit, "
				+ "monthly_transaction_amount_limit, created_at, updated_at) select gen_random_uuid(), t, "
				+ "case when t % 4 = 0 then null else 100 + (t * 37) % 1900 end, "
				+ "case when t % 4 = 1 then null else 5000 + (t * 911) % 95000 end, now(), now() "
				+ "from generate_series(1, " + TENANTS + ") t where t % 2 = 0 or t % 3 = 0 order by t");
		st.execute("create temp table gen as select i, 1 + floor(" + TENANTS + " * power(random(), 2))::int as tenant_id, "
				+ "timestamptz '2026-02-28 00:00:00+00' - random() * interval '120 days' as created_at, "
				+ "round((1 + random() * 499)::numeric, 2) as amount, random() as r from generate_series(1, " + ROWS
				+ ") i");
		st.execute("insert into checkout_sessions (public_id, tenant_id, tenant_gateway_id, external_id, amount, token_hash, "
				+ "status, expires_at, created_at, updated_at) select gen_random_uuid(), tenant_id, tenant_id, 'o' || i, "
				+ "amount, md5(i::text) || md5((i + 1)::text), 'COMPLETED', created_at + interval '15 minutes', "
				+ "created_at, created_at from gen order by i");
		st.execute("insert into transactions (public_id, tenant_id, tenant_gateway_id, checkout_session_id, external_id, "
				+ "amount, status, created_at, updated_at) select gen_random_uuid(), tenant_id, tenant_id, i, 'o' || i, "
				+ "amount, case when r < 0.70 then 'APPROVED' when r < 0.85 then 'DECLINED' when r < 0.95 then 'FAILED' "
				+ "else 'PENDING' end, created_at, created_at from gen order by i");
		st.execute("analyze");
	}
}
