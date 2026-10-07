package com.kodicia.billing.shared;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/**
 * Probes the DataSource once, as soon as it is created, so that an unreachable database at boot produces ONE clear
 * ERROR line (where it tried to connect and what to check) instead of an anonymous Hikari/Flyway stack trace several
 * layers down. The line names only {@code host:port/database}: user info, query and parameters of the JDBC URL (where
 * credentials live) are dropped, and the driver message is never copied. Hikari's own
 * {@code initialization-fail-timeout} decides how long the probe waits for a slow database. The probe then aborts the
 * startup with a short exception that has no cause, so the driver text does not reach the log through it either.
 */
@Component
public class StartupDatabaseCheck implements BeanPostProcessor {

	private static final Logger log = LoggerFactory.getLogger(StartupDatabaseCheck.class);
	private static final java.util.regex.Pattern PLAIN_TARGET = java.util.regex.Pattern
			.compile("(\\[[0-9A-Fa-f:.]+\\]|[A-Za-z0-9._\\-]+)(:[0-9]{1,5})?(/[A-Za-z0-9_.\\-]+)?");

	@Override
	public Object postProcessAfterInitialization(Object bean, String beanName) {
		if (!(bean instanceof DataSource dataSource)) {
			return bean;
		}
		try (Connection ignored = dataSource.getConnection()) {
			return bean;
		}
		catch (SQLException | RuntimeException e) {
			log.error(
					"Cannot reach the database at {} (last error: {}). Check that the database is running and "
							+ "reachable from this host (host and port in DB_URL) and that the configured credentials "
							+ "are accepted. Startup aborted{}.",
					target(dataSource), rootClassName(e), waited(dataSource));
			if (bean instanceof HikariDataSource hikari) {
				hikari.close();
			}
			throw new IllegalStateException("Startup aborted: the database is unreachable (see the error logged above)");
		}
	}

	private static String waited(DataSource dataSource) {
		if (dataSource instanceof HikariDataSource hikari && hikari.getInitializationFailTimeout() > 0) {
			return " after waiting up to " + (hikari.getInitializationFailTimeout() / 1000) + "s";
		}
		return "";
	}

	private static String rootClassName(Throwable failure) {
		Throwable root = failure;
		for (int depth = 0; root.getCause() != null && root.getCause() != root && depth < 25; depth++) {
			root = root.getCause();
		}
		return root.getClass().getSimpleName();
	}

	private static String target(DataSource dataSource) {
		if (dataSource instanceof HikariDataSource hikari && hikari.getJdbcUrl() != null) {
			return safeTarget(hikari.getJdbcUrl());
		}
		return "the configured datasource";
	}

	/** {@code host:port/database} of a JDBC URL, without user info, query string or {@code ;} parameters. */
	static String safeTarget(String jdbcUrl) {
		String url = jdbcUrl.startsWith("jdbc:") ? jdbcUrl.substring("jdbc:".length()) : jdbcUrl;
		int authority = url.indexOf("://");
		if (authority < 0) {
			int colon = url.indexOf(':');
			return (colon > 0 ? url.substring(0, colon) : "database") + " (embedded or non-network URL)";
		}
		String rest = url.substring(authority + 3);
		int cut = indexOfAny(rest, '?', ';');
		if (cut >= 0) {
			rest = rest.substring(0, cut);
		}
		int at = rest.lastIndexOf('@');
		String candidate = at >= 0 ? rest.substring(at + 1) : rest;
		// Only a plain host[:port][/database] is ever shown; anything else (a credential that contained a URL
		// delimiter, say) is replaced rather than risk printing a fragment of it.
		return PLAIN_TARGET.matcher(candidate).matches() ? candidate : "the configured database (URL not shown)";
	}

	private static int indexOfAny(String value, char... chars) {
		int first = -1;
		for (char c : chars) {
			int i = value.indexOf(c);
			if (i >= 0 && (first < 0 || i < first)) {
				first = i;
			}
		}
		return first;
	}
}
