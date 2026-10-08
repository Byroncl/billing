package com.kodicia.billing.roles;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * A real {@link JdbcTemplate} over the application's DataSource that records every SQL statement that reaches the JDBC
 * driver (prepared or plain) and can be told to fail like an unreachable database. It joins the transaction of the test
 * (the connection is the one bound to it), so what it reads sees the test's own writes. Test support only.
 */
final class CountingJdbcTemplate extends JdbcTemplate {

	private final CountingDataSource counting;

	CountingJdbcTemplate(DataSource dataSource) {
		this(new CountingDataSource(dataSource));
	}

	private CountingJdbcTemplate(CountingDataSource counting) {
		super(counting);
		this.counting = counting;
	}

	/** Every following statement fails with this exception (before reaching the database). */
	void failWith(DataAccessException exception) {
		counting.failure = exception;
	}

	void recover() {
		counting.failure = null;
	}

	void reset() {
		counting.statements.clear();
	}

	List<String> statements() {
		return List.copyOf(counting.statements);
	}

	/** Statements that insert, update or delete. */
	long writes() {
		return counting.statements.stream().map(s -> s.trim().toLowerCase(Locale.ROOT))
				.filter(s -> s.startsWith("insert") || s.startsWith("update") || s.startsWith("delete")).count();
	}

	private static final class CountingDataSource extends DelegatingDataSource {

		final List<String> statements = new CopyOnWriteArrayList<>();
		volatile DataAccessException failure;

		CountingDataSource(DataSource target) {
			super(target);
		}

		@Override
		public Connection getConnection() throws SQLException {
			if (failure != null) {
				throw failure;
			}
			DataSource target = getTargetDataSource();
			Connection real = DataSourceUtils.getConnection(target);
			InvocationHandler handler = (proxy, method, args) -> {
				try {
					if (method.getName().equals("close")) {
						DataSourceUtils.releaseConnection(real, target);
						return null;
					}
					if (method.getName().equals("prepareStatement") && args != null && args.length > 0
							&& args[0] instanceof String sql) {
						statements.add(sql);
					}
					Object result = method.invoke(real, args);
					if (method.getName().equals("createStatement") && result instanceof Statement statement) {
						return statementProxy(statement);
					}
					return result;
				}
				catch (InvocationTargetException e) {
					throw e.getCause();
				}
			};
			return (Connection) Proxy.newProxyInstance(CountingJdbcTemplate.class.getClassLoader(),
					new Class<?>[] { Connection.class }, handler);
		}

		private Statement statementProxy(Statement statement) {
			InvocationHandler handler = (proxy, method, args) -> {
				try {
					if (method.getName().startsWith("execute") && args != null && args.length > 0 && args[0] instanceof String sql) {
						statements.add(sql);
					}
					return method.invoke(statement, args);
				}
				catch (InvocationTargetException e) {
					throw e.getCause();
				}
			};
			return (Statement) Proxy.newProxyInstance(CountingJdbcTemplate.class.getClassLoader(),
					new Class<?>[] { Statement.class }, handler);
		}
	}
}
