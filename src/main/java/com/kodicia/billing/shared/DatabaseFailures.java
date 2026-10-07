package com.kodicia.billing.shared;

import com.kodicia.billing.auth.ProblemResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.hibernate.exception.JDBCConnectionException;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * THE shared notion of "the database is unreachable": one classifier used by the HTTP exception mapping, the
 * authentication filters (which run before the MVC advice) and the schedulers, plus the one fixed 503 answer.
 *
 * <p>A failure counts when its cause chain contains a connection-class failure. A lock timeout
 * ({@link PessimisticLockingFailureException}) never counts: it has its own answer and is not an outage. The answer
 * never carries SQL, host, URL or driver text, and the log line never carries a stack trace.
 */
public final class DatabaseFailures {

	/** Fixed on purpose: the cause (host, port, SQL, driver message) is never reported to a caller. */
	public static final String DETAIL = "The service is temporarily unavailable. Please retry.";
	public static final int RETRY_AFTER_SECONDS = 5;
	/** At most one log line per source in this interval during an outage. */
	static final Duration LOG_INTERVAL = Duration.ofSeconds(30);

	private static final int MAX_CHAIN = 25;
	private static final DatabaseFailureReporter REPORTER = new DatabaseFailureReporter(
			LoggerFactory.getLogger(DatabaseFailures.class), System::nanoTime, LOG_INTERVAL);

	private DatabaseFailures() {
	}

	/** The shared, collapsing reporter. */
	public static DatabaseFailureReporter reporter() {
		return REPORTER;
	}

	/** Logs a connection-class failure for {@code source} (collapsed, WARN, no stack trace, no driver text). */
	public static void report(String source, Throwable failure) {
		REPORTER.report(source, failure);
	}

	/** True when {@code failure} (or anything in its cause chain) is a connection-class failure. */
	public static boolean isConnectionFailure(Throwable failure) {
		List<Throwable> chain = chain(failure);
		if (chain.stream().anyMatch(PessimisticLockingFailureException.class::isInstance)) {
			return false;
		}
		return chain.stream().anyMatch(DatabaseFailures::isConnectionClass);
	}

	private static boolean isConnectionClass(Throwable t) {
		if (t instanceof CannotGetJdbcConnectionException || t instanceof DataAccessResourceFailureException
				|| t instanceof CannotCreateTransactionException || t instanceof TransientDataAccessResourceException
				|| t instanceof QueryTimeoutException || t instanceof JDBCConnectionException
				|| t instanceof SQLTransientConnectionException || t instanceof SQLRecoverableException
				|| t instanceof SQLNonTransientConnectionException) {
			return true;
		}
		if (t instanceof SQLException sql && sql.getSQLState() != null) {
			String state = sql.getSQLState();
			// 08xxx connection exception; 57P01/02/03 the server is shutting down or not accepting connections.
			return state.startsWith("08") || state.equals("57P01") || state.equals("57P02") || state.equals("57P03");
		}
		return false;
	}

	private static List<Throwable> chain(Throwable failure) {
		List<Throwable> chain = new ArrayList<>();
		Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		for (Throwable t = failure; t != null && chain.size() < MAX_CHAIN && seen.add(t); t = t.getCause()) {
			chain.add(t);
		}
		return chain;
	}

	/** Class names only (never messages): the type of the failure and of the first connection-class cause. */
	static String describe(Throwable failure) {
		StringBuilder sb = new StringBuilder(failure == null ? "unknown" : failure.getClass().getSimpleName());
		for (Throwable t : chain(failure)) {
			if (t != failure && isConnectionClass(t)) {
				sb.append(" caused by ").append(t.getClass().getSimpleName());
				break;
			}
		}
		return sb.toString();
	}

	/**
	 * What an authentication filter does when its database lookup threw: a connection-class failure is answered with
	 * the shared 503 (never 401, since it is not the caller's fault, and never a pass-through: the request stops
	 * here); any other failure is rethrown exactly as before.
	 */
	public static void failClosed(HttpServletRequest request, HttpServletResponse response, RuntimeException failure,
			String source) throws IOException {
		if (!isConnectionFailure(failure)) {
			throw failure;
		}
		report(source, failure);
		writeUnavailable(request, response);
	}

	/**
	 * Writes the fixed 503 problem ({@code application/problem+json}, {@code Retry-After}) from anywhere that owns the
	 * response: the exception resolver and the authentication filters.
	 */
	public static void writeUnavailable(HttpServletRequest request, HttpServletResponse response) throws IOException {
		response.setHeader("Retry-After", String.valueOf(RETRY_AFTER_SECONDS));
		ProblemResponses.write(request, response, HttpStatus.SERVICE_UNAVAILABLE, DETAIL);
	}
}
