package com.kodicia.billing.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * The business-gauge scheduler during a database outage (T23 rules): the tick never throws, keeps the last values, logs
 * one collapsed WARN without a stack trace, and recovers on the first tick after the database is back. Committed rows
 * (no test transaction) with a private job type keep the assertions independent of every other test.
 */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
public class BusinessGaugesOutageTest {

	static final String TYPE = "OBS_OUTAGE_TEST";

	@Autowired
	DataSource dataSource;

	private final AtomicBoolean down = new AtomicBoolean();

	@AfterEach
	void cleanUp() {
		new JdbcTemplate(dataSource).update("delete from outbox_jobs where type = ?", TYPE);
	}

	private DataSource switchable() {
		return new DelegatingDataSource(dataSource) {
			@Override
			public Connection getConnection() throws SQLException {
				if (down.get()) {
					throw new SQLTransientConnectionException("database is down");
				}
				return super.getConnection();
			}
		};
	}

	private void insertPendingJob(long aggregateId) {
		Instant now = Instant.now();
		new JdbcTemplate(dataSource).update(
				"insert into outbox_jobs (type, aggregate_id, status, attempts, max_attempts, next_attempt_at, created_at, updated_at) "
						+ "values (?, ?, 'PENDING', 0, 8, ?, ?, ?)",
				TYPE, aggregateId, Timestamp.from(now.minusSeconds(120)), Timestamp.from(now), Timestamp.from(now));
	}

	private static double value(MeterRegistry registry) {
		return registry.get("kodicia.outbox.jobs").tag("type", TYPE).tag("status", "PENDING").gauge().value();
	}

	@Test
	void theSchedulerSurvivesADatabaseFailureKeepsTheLastValuesAndRecovers(CapturedOutput output) {
		MeterRegistry registry = new SimpleMeterRegistry();
		BusinessGauges gauges = new BusinessGauges(new JdbcTemplate(switchable()), Clock.systemUTC(), List.of(),
				Duration.ofDays(7));
		gauges.bindTo(registry);
		BusinessGaugesScheduler scheduler = new BusinessGaugesScheduler(gauges);

		insertPendingJob(1);
		scheduler.run();
		assertThat(value(registry)).isEqualTo(1);
		assertThat(registry.get("kodicia.outbox.oldest.due.seconds").tag("type", TYPE).gauge().value())
				.isGreaterThanOrEqualTo(120);

		down.set(true);
		insertPendingJob(2);
		assertThatCode(scheduler::run).doesNotThrowAnyException();
		assertThatCode(scheduler::run).doesNotThrowAnyException();
		assertThat(value(registry)).as("last values are kept during the outage").isEqualTo(1);
		assertThat(output.getAll()).doesNotContain("\tat ").doesNotContain("database is down");

		down.set(false);
		scheduler.run();
		assertThat(value(registry)).as("recovered by itself").isEqualTo(2);
	}

	@Test
	void aNonConnectionFailureIsAlsoContainedAndNamedByClassOnly(CapturedOutput output) {
		MeterRegistry registry = new SimpleMeterRegistry();
		JdbcTemplate broken = new JdbcTemplate(new DelegatingDataSource(dataSource) {
			@Override
			public Connection getConnection() {
				throw new UnsupportedOperationException("secret detail that must not be logged");
			}
		});
		BusinessGauges gauges = new BusinessGauges(broken, Clock.systemUTC(), List.of(), Duration.ofDays(7));
		gauges.bindTo(registry);

		assertThatCode(() -> new BusinessGaugesScheduler(gauges).run()).doesNotThrowAnyException();
		assertThat(output.getAll()).contains("UnsupportedOperationException").doesNotContain("secret detail");
	}
}
