package com.kodicia.billing.crypto;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * An {@link EncryptedColumn} over plain portable SQL (JdbcTemplate): no database-specific functions, so the same
 * statements run on H2 (tests) and PostgreSQL. Table and column names are constants of the subclasses (never user
 * input); every value is a bind parameter. Key ids are matched with {@code LIKE '<id>.%'}, which is exact because ids are
 * {@code [a-z0-9]} (no wildcard or escape characters) and a value belongs to at most one id.
 *
 * <p><b>Why JDBC and not JPQL/entities:</b> the job moves opaque ciphertext of three unrelated tables and must update ONLY
 * that column plus the version, atomically, without loading entities (which would drag their lazy graphs and could
 * overwrite concurrent changes at flush). A single conditional {@code UPDATE} is the compare-and-set. The row's
 * {@code updated_at} is deliberately NOT touched: re-encryption is not a user-visible change.
 *
 * <p><b>Row claims:</b> {@link #nextBatchClaimed} appends {@code FOR UPDATE SKIP LOCKED} to the same query (H2 and
 * PostgreSQL both accept it, as the outbox claim already relies on), so a job can run on two instances with disjoint
 * batches. The conditional update stays the final safety net even without the claim.
 */
public abstract class JdbcEncryptedColumn implements EncryptedColumn {

	private static final String LEGACY = "legacy";
	private static final String UNKNOWN = "unknown";

	private final JdbcTemplate jdbc;
	private final String table;
	private final String idColumn;
	private final String column;
	private final boolean versioned;
	private final Set<Class<?>> writers;

	protected JdbcEncryptedColumn(JdbcTemplate jdbc, String table, String idColumn, String column, boolean versioned,
			Set<Class<?>> writers) {
		this.jdbc = jdbc;
		this.table = table;
		this.idColumn = idColumn;
		this.column = column;
		this.versioned = versioned;
		this.writers = Set.copyOf(writers);
	}

	@Override
	public String table() {
		return table;
	}

	@Override
	public String idColumn() {
		return idColumn;
	}

	@Override
	public String column() {
		return column;
	}

	@Override
	public boolean versioned() {
		return versioned;
	}

	@Override
	public Set<Class<?>> writers() {
		return writers;
	}

	@Override
	public Map<String, Long> countByKeyId(Collection<String> knownKeyIds) {
		Set<String> ids = new LinkedHashSet<>(knownKeyIds);
		StringBuilder sql = new StringBuilder("select count(*), count(case when ").append(column)
				.append(" not like '%.%' then 1 end)");
		List<Object> args = new ArrayList<>();
		for (String id : ids) {
			if (!CiphertextFormat.isValidKeyId(id)) {
				throw new IllegalArgumentException("Invalid key id");
			}
			sql.append(", count(case when ").append(column).append(" like ? then 1 end)");
			args.add(id + ".%");
		}
		sql.append(" from ").append(table).append(" where ").append(column).append(" is not null");
		return jdbc.query(sql.toString(), rs -> {
			rs.next();
			long total = rs.getLong(1);
			long legacy = rs.getLong(2);
			long known = 0;
			Map<String, Long> counts = new LinkedHashMap<>();
			int index = 3;
			for (String id : ids) {
				long n = rs.getLong(index++);
				counts.put(id, n);
				known += n;
			}
			counts.put(LEGACY, legacy);
			counts.put(UNKNOWN, Math.max(0, total - known - legacy));
			return counts;
		}, args.toArray());
	}

	@Override
	public List<EncryptedRow> nextBatch(String activeKeyId, long afterId, int limit) {
		return select(activeKeyId, afterId, limit, "");
	}

	@Override
	public List<EncryptedRow> nextBatchClaimed(String activeKeyId, long afterId, int limit) {
		return select(activeKeyId, afterId, limit, " for update skip locked");
	}

	private List<EncryptedRow> select(String activeKeyId, long afterId, int limit, String lockClause) {
		if (!CiphertextFormat.isValidKeyId(activeKeyId)) {
			throw new IllegalArgumentException("Invalid key id");
		}
		if (limit < 1) {
			throw new IllegalArgumentException("limit must be positive");
		}
		String sql = "select " + idColumn + (versioned ? ", version" : "") + ", " + column + " from " + table
				+ " where " + column + " is not null and " + column + " not like ? and " + idColumn
				+ " > ? order by " + idColumn + " limit ?" + lockClause;
		return jdbc.query(sql, (rs, n) -> {
			if (versioned) {
				return new EncryptedRow(rs.getLong(1), rs.getLong(2), rs.getString(3));
			}
			return new EncryptedRow(rs.getLong(1), null, rs.getString(2));
		}, activeKeyId + ".%", afterId, limit);
	}

	@Override
	public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
		int updated;
		if (versioned) {
			if (expected.version() == null) {
				throw new IllegalArgumentException("A versioned column needs the row version");
			}
			updated = jdbc.update("update " + table + " set " + column + " = ?, version = version + 1 where " + idColumn
					+ " = ? and version = ? and " + column + " = ?", newCiphertext, expected.id(), expected.version(),
					expected.ciphertext());
		}
		else {
			updated = jdbc.update("update " + table + " set " + column + " = ? where " + idColumn + " = ? and "
					+ column + " = ?", newCiphertext, expected.id(), expected.ciphertext());
		}
		return updated == 1;
	}
}
