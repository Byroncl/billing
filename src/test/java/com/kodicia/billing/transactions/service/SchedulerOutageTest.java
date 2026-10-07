package com.kodicia.billing.transactions.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.outbox.OutboxScheduler;
import com.kodicia.billing.outbox.OutboxWorker;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.CannotGetJdbcConnectionException;

/**
 * A database outage during a scheduler tick must not kill the scheduler (nothing escapes the scheduled method), must
 * not flood the log (WARN without stack trace, collapsed) and the next tick after the database is back must work.
 */
class SchedulerOutageTest {

	private static final String LEAK = "jdbc:postgresql://secret-host.internal:5432/billing?password=hunter2";

	private final ch.qos.logback.classic.Logger root = (ch.qos.logback.classic.Logger) LoggerFactory
			.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
	private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

	@BeforeEach
	void attach() {
		appender.start();
		root.addAppender(appender);
	}

	@AfterEach
	void detach() {
		root.detachAppender(appender);
	}

	private List<ILoggingEvent> warnings() {
		return appender.list.stream().filter(e -> e.getLevel().isGreaterOrEqual(Level.WARN)).toList();
	}

	private void assertQuietAndSafe(List<ILoggingEvent> events) {
		assertThat(events).allSatisfy(e -> {
			assertThat(e.getThrowableProxy()).as("no stack trace in a scheduler warning").isNull();
			assertThat(e.getFormattedMessage()).doesNotContain("hunter2").doesNotContain("secret-host")
					.doesNotContain("jdbc:");
		});
	}

	private static Throwable outage() {
		return new CannotGetJdbcConnectionException(LEAK, new SQLTransientConnectionException(LEAK));
	}

	@Test
	void outboxPollSurvivesAnOutageCollapsesItsWarningsAndResumes() {
		OutboxWorker worker = mock(OutboxWorker.class);
		OutboxScheduler scheduler = new OutboxScheduler(worker);

		for (int tick = 0; tick < 50; tick++) {
			doThrow(outage()).when(worker).runOnce();
			scheduler.poll();
		}
		assertThat(warnings()).as("one collapsed warning for 50 failing ticks").hasSizeLessThanOrEqualTo(1);
		assertQuietAndSafe(warnings());

		doReturn(3).when(worker).runOnce();
		scheduler.poll();
		verify(worker, times(51)).runOnce();
	}

	@Test
	void reconcilerSurvivesAnOutageCollapsesItsWarningsAndResumes() {
		PendingTransactionReconciler reconciler = mock(PendingTransactionReconciler.class);
		ChargeReconcileScheduler scheduler = new ChargeReconcileScheduler(reconciler);

		for (int tick = 0; tick < 50; tick++) {
			doThrow(outage()).when(reconciler).reconcile();
			scheduler.reconcile();
		}
		assertThat(warnings()).hasSizeLessThanOrEqualTo(1);
		assertQuietAndSafe(warnings());

		doReturn(new PendingTransactionReconciler.Result(0, 0)).when(reconciler).reconcile();
		scheduler.reconcile();
		verify(reconciler, times(51)).reconcile();
	}

	@Test
	void idempotencyCleanupSurvivesAnOutageCollapsesItsWarningsAndResumes() {
		IdempotencyKeyCleanup cleanup = mock(IdempotencyKeyCleanup.class);
		IdempotencyCleanupScheduler scheduler = new IdempotencyCleanupScheduler(cleanup);

		for (int tick = 0; tick < 50; tick++) {
			doThrow(outage()).when(cleanup).deleteExpired();
			scheduler.run();
		}
		assertThat(warnings()).hasSizeLessThanOrEqualTo(1);
		assertQuietAndSafe(warnings());

		doReturn(2).when(cleanup).deleteExpired();
		scheduler.run();
		verify(cleanup, times(51)).deleteExpired();
	}

	@Test
	void anotherFailureStillOnlyProducesAStackTraceFreeWarningPerTickAndTheLoopSurvives() {
		OutboxWorker worker = mock(OutboxWorker.class);
		when(worker.runOnce()).thenThrow(new IllegalStateException("bug " + LEAK));
		OutboxScheduler scheduler = new OutboxScheduler(worker);

		scheduler.poll();
		scheduler.poll();

		assertThat(warnings()).hasSize(2);
		assertThat(warnings()).allSatisfy(e -> assertThat(e.getThrowableProxy()).isNull());
		assertThat(warnings()).allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain("hunter2"));
	}

	@Test
	void aSqlStateClass08FailureIsAnOutageToo() {
		OutboxWorker worker = mock(OutboxWorker.class);
		when(worker.runOnce()).thenThrow(new org.springframework.dao.DataAccessResourceFailureException(LEAK,
				new SQLException(LEAK, "08006")));
		OutboxScheduler scheduler = new OutboxScheduler(worker);

		for (int tick = 0; tick < 10; tick++) {
			scheduler.poll();
		}
		assertThat(warnings()).hasSizeLessThanOrEqualTo(1);
	}
}
