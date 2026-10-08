package com.kodicia.billing.crypto;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The progress document of a run: per registered column its {@link ColumnState}, the current pass, the last processed row
 * id (the resume cursor), the number of rows processed (or, in a dry run, that would be) and the failure counts per code.
 * Counts and states only: never a key, plaintext or ciphertext.
 *
 * <p><b>Canonical form.</b> The document is stored in a JSON column. Hibernate compares the loaded map with the one it is
 * given at flush time, so {@link #toMap()} produces exactly the shape the JSON column returns when read back (plain maps,
 * strings, and numbers as {@link Integer} when they fit and {@link Long} otherwise). Writing a document that is equal to
 * the stored one therefore never marks the row dirty.
 *
 * <pre>{"columns": {"tenant_gateways.credentials_encrypted": {"state": "RUNNING", "pass": 1, "lastId": 40,
 *   "processed": 38, "UNKNOWN_KEY": 0, "CORRUPT": 2, "CONFLICT": 0}}, "error": "STEP_FAILED"}</pre>
 */
public final class RotationProgress {

	static final String COLUMNS = "columns";
	static final String ERROR = "error";

	private final Map<String, ColumnProgress> columns = new LinkedHashMap<>();
	private String error;

	private RotationProgress() {
	}

	/** A document with every named column PENDING at pass 1. */
	public static RotationProgress initial(Collection<String> columnNames) {
		RotationProgress progress = new RotationProgress();
		columnNames.forEach(progress::column);
		return progress;
	}

	/** Parses a stored document; an absent or empty one is an empty progress. */
	@SuppressWarnings("unchecked")
	public static RotationProgress fromMap(Map<String, Object> document) {
		RotationProgress progress = new RotationProgress();
		if (document == null) {
			return progress;
		}
		Object columns = document.get(COLUMNS);
		if (columns instanceof Map<?, ?> byName) {
			((Map<String, Object>) byName).forEach((name, value) -> {
				ColumnProgress c = progress.column(name);
				if (value instanceof Map<?, ?> fields) {
					Map<String, Object> f = (Map<String, Object>) fields;
					c.state = f.get("state") instanceof String s ? ColumnState.valueOf(s) : ColumnState.PENDING;
					c.pass = (int) number(f.get("pass"), 1);
					c.lastId = number(f.get("lastId"), 0);
					c.processed = number(f.get("processed"), 0);
					c.unknownKey = number(f.get("UNKNOWN_KEY"), 0);
					c.corrupt = number(f.get("CORRUPT"), 0);
					c.conflict = number(f.get("CONFLICT"), 0);
				}
			});
		}
		if (document.get(ERROR) instanceof String e) {
			progress.error = e;
		}
		return progress;
	}

	/** The canonical map to store (see the class comment). */
	public Map<String, Object> toMap() {
		Map<String, Object> byName = new LinkedHashMap<>();
		columns.forEach((name, c) -> {
			Map<String, Object> fields = new LinkedHashMap<>();
			fields.put("state", c.state.name());
			fields.put("pass", canonical(c.pass));
			fields.put("lastId", canonical(c.lastId));
			fields.put("processed", canonical(c.processed));
			fields.put("UNKNOWN_KEY", canonical(c.unknownKey));
			fields.put("CORRUPT", canonical(c.corrupt));
			fields.put("CONFLICT", canonical(c.conflict));
			byName.put(name, fields);
		});
		Map<String, Object> document = new LinkedHashMap<>();
		document.put(COLUMNS, byName);
		if (error != null) {
			document.put(ERROR, error);
		}
		return document;
	}

	/** The progress of {@code name}, created PENDING when the document does not know it yet. */
	public ColumnProgress column(String name) {
		return columns.computeIfAbsent(name, ColumnProgress::new);
	}

	/** Every column in registry order. */
	public Collection<ColumnProgress> columns() {
		return Collections.unmodifiableCollection(new ArrayList<>(columns.values()));
	}

	/** A fixed code naming why the run failed, or null. */
	public String error() {
		return error;
	}

	void setError(String error) {
		this.error = error;
	}

	private static long number(Object value, long fallback) {
		return value instanceof Number n ? n.longValue() : fallback;
	}

	private static Object canonical(long value) {
		return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? (Object) Integer.valueOf((int) value)
				: (Object) Long.valueOf(value);
	}

	/** One column's counters inside a run. */
	public static final class ColumnProgress {

		private final String name;
		ColumnState state = ColumnState.PENDING;
		int pass = 1;
		long lastId;
		long processed;
		long unknownKey;
		long corrupt;
		long conflict;

		private ColumnProgress(String name) {
			this.name = name;
		}

		public String name() {
			return name;
		}

		public ColumnState state() {
			return state;
		}

		/** The current pass over the column (1 = the forward pass, 2 and 3 = bounded conflict follow-ups). */
		public int pass() {
			return pass;
		}

		/** The id of the last row the current pass looked at: where a resumed run continues. Internal: never exposed. */
		public long lastId() {
			return lastId;
		}

		/** Rows re-encrypted (in a dry run: rows that would be). */
		public long processed() {
			return processed;
		}

		/** Rows whose key id is not in the keyring (left untouched). */
		public long unknownKey() {
			return unknownKey;
		}

		/** Rows that could not be decrypted or failed verification (left untouched). */
		public long corrupt() {
			return corrupt;
		}

		/** Rows a normal request changed or locked during the CURRENT pass (they are retried by the next pass). */
		public long conflict() {
			return conflict;
		}
	}
}
