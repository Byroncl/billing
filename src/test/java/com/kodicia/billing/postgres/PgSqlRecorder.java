package com.kodicia.billing.postgres;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Records the SQL Hibernate sends, so the EXPLAIN test can explain the exact statements the reports run. */
public class PgSqlRecorder implements StatementInspector {

	static final List<String> SQL = new CopyOnWriteArrayList<>();

	@Override
	public String inspect(String sql) {
		SQL.add(sql);
		return sql;
	}
}
