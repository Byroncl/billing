package com.kodicia.billing.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import java.sql.SQLTransientConnectionException;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.CannotGetJdbcConnectionException;

/** How the outbox handler maps one executed batch to a job outcome (no database, no Spring). */
class ReencryptJobHandlerTest {

	final ReencryptionExecutor executor = mock(ReencryptionExecutor.class);
	final RotationRunService runs = mock(RotationRunService.class);
	final ReencryptJobHandler handler = new ReencryptJobHandler(executor, runs);
	ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void capture() {
		logs = new ListAppender<>();
		logs.start();
		((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
	}

	@AfterEach
	void release() {
		((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
	}

	private static OutboxJob job(long runId) {
		return OutboxJob.create(ReencryptJobHandler.TYPE, runId, null, 8, Instant.parse("2026-03-01T10:00:00Z"));
	}

	@Test
	void theTypeIsReencrypt() {
		assertThat(handler.type()).isEqualTo("REENCRYPT");
	}

	@Test
	void moreWorkLeftIsADeferralNotAFailedAttempt() {
		when(executor.step(7L)).thenReturn(StepOutcome.MORE);

		JobOutcome outcome = handler.handle(job(7));

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(outcome.deferral()).isTrue();
		assertThat(outcome.delay()).isPositive();
	}

	@Test
	void aBatchHeldByAnotherInstanceIsAShortDeferral() {
		when(executor.step(7L)).thenReturn(StepOutcome.BUSY);

		JobOutcome outcome = handler.handle(job(7));

		assertThat(outcome.deferral()).isTrue();
		assertThat(outcome.delay()).isPositive();
	}

	@Test
	void aFinishedRunEndsTheJob() {
		when(executor.step(7L)).thenReturn(StepOutcome.FINISHED);

		assertThat(handler.handle(job(7)).kind()).isEqualTo(JobOutcome.Kind.DONE);
	}

	@Test
	void aDatabaseOutageIsADeferralWithOneCollapsedWarnAndNoStackTrace() {
		when(executor.step(7L)).thenThrow(
				new CannotGetJdbcConnectionException("db down jdbc:postgresql://secret-host/db", new SQLTransientConnectionException("down")));

		JobOutcome first = handler.handle(job(7));
		JobOutcome second = handler.handle(job(7));

		assertThat(first.deferral()).isTrue();
		assertThat(second.deferral()).isTrue();
		assertThat(logs.list).filteredOn(e -> e.getLevel().toInt() >= ch.qos.logback.classic.Level.WARN.toInt())
				.hasSizeLessThanOrEqualTo(1).allSatisfy(e -> {
					assertThat(e.getThrowableProxy()).isNull();
					assertThat(e.getFormattedMessage()).doesNotContain("secret-host");
				});
	}

	@Test
	void anUnexpectedErrorRetriesWithAFixedReasonAndNeverTheMessage() {
		when(executor.step(7L)).thenThrow(new IllegalStateException("boom SENTINEL-PLAINTEXT"));

		JobOutcome outcome = handler.handle(job(7));

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(outcome.deferral()).isFalse();
		assertThat(outcome.reason()).isEqualTo("REENCRYPT_STEP_FAILED").doesNotContain("SENTINEL");
	}

	@Test
	void repeatedUnexpectedErrorsFailTheRunInsteadOfRetryingForever() {
		when(executor.step(7L)).thenThrow(new IllegalStateException("boom"));
		OutboxJob job = job(7);
		org.springframework.test.util.ReflectionTestUtils.setField(job, "attempts", ReencryptJobHandler.MAX_STEP_FAILURES);

		JobOutcome outcome = handler.handle(job);

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.DONE);
		verify(runs).failRun(7L, RotationRun.ERROR_STEP_FAILED);
	}

	@Test
	void whenTheJobDeadlinePassesTheRunIsFailed() {
		handler.onExhausted(job(9));

		verify(runs).failRun(9L, RotationRun.ERROR_DEADLINE);
	}
}
