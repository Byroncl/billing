package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.util.stream.Stream;
import org.hibernate.exception.JDBCConnectionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

/** The ONE classifier shared by the exception mapping, the auth filters and the schedulers. */
class DatabaseFailuresTest {

	static Stream<Throwable> connectionFailures() {
		SQLException down = new SQLException("connection refused", "08001");
		return Stream.of(new CannotGetJdbcConnectionException("no connection", down),
				new DataAccessResourceFailureException("resource"), new CannotCreateTransactionException("tx", down),
				new TransientDataAccessResourceException("transient"), new QueryTimeoutException("timeout"),
				new JDBCConnectionException("lost", down),
				new JpaSystemException(new PersistenceException("wrapped", new JDBCConnectionException("lost", down))),
				new SQLTransientConnectionException("HikariPool-1 - Connection is not available"),
				new SQLRecoverableException("recoverable"), new SQLNonTransientConnectionException("closed"),
				new SQLException("SQLState class 08", "08006"), new SQLException("admin shutdown", "57P01"),
				new SQLException("cannot connect now", "57P03"),
				new TransactionSystemException("commit failed", new SQLTransientConnectionException("gone")),
				new RuntimeException("outer", new RuntimeException("middle", new SQLRecoverableException("deep"))));
	}

	@ParameterizedTest
	@MethodSource("connectionFailures")
	void connectionClassFailuresAreRecognised(Throwable failure) {
		assertThat(DatabaseFailures.isConnectionFailure(failure)).isTrue();
	}

	static Stream<Throwable> otherFailures() {
		return Stream.of(new IllegalStateException("boom"), new NullPointerException(),
				new DataIntegrityViolationException("duplicate key"),
				new JpaSystemException(new PersistenceException("not a connection problem")),
				new SQLException("unique violation", "23505"), new SQLIntegrityConstraintViolationException("x", "23000"),
				new SQLException("no state"), new RuntimeException("wrapper", new IllegalArgumentException("bad")));
	}

	@ParameterizedTest
	@MethodSource("otherFailures")
	void everythingElseIsLeftAlone(Throwable failure) {
		assertThat(DatabaseFailures.isConnectionFailure(failure)).isFalse();
	}

	@Test
	void aLockTimeoutIsNeverAConnectionFailureEvenWhenItWrapsAQueryTimeout() {
		assertThat(DatabaseFailures.isConnectionFailure(new CannotAcquireLockException("lock"))).isFalse();
		assertThat(DatabaseFailures.isConnectionFailure(
				new CannotAcquireLockException("lock", new SQLException("lock_timeout", "55P03")))).isFalse();
		assertThat(DatabaseFailures.isConnectionFailure(
				new CannotAcquireLockException("lock", new QueryTimeoutException("statement timeout")))).isFalse();
	}

	@Test
	void nullAndCyclicCauseChainsAreSafe() {
		assertThat(DatabaseFailures.isConnectionFailure(null)).isFalse();
		RuntimeException a = new RuntimeException("a");
		RuntimeException b = new RuntimeException("b", a);
		a.initCause(b);
		assertThat(DatabaseFailures.isConnectionFailure(a)).isFalse();
	}

	@Test
	void theFixedAnswerNeverCarriesDriverText() {
		assertThat(DatabaseFailures.DETAIL).isEqualTo("The service is temporarily unavailable. Please retry.");
		assertThat(DatabaseFailures.RETRY_AFTER_SECONDS).isEqualTo(5);
	}
}
