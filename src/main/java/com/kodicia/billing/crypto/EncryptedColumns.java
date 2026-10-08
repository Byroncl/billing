package com.kodicia.billing.crypto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

/** The registry of every {@link EncryptedColumn} bean, by name. */
@Component
public class EncryptedColumns {

	private final Map<String, EncryptedColumn> byName = new LinkedHashMap<>();

	public EncryptedColumns(List<EncryptedColumn> columns) {
		for (EncryptedColumn column : columns) {
			if (byName.putIfAbsent(column.name(), column) != null) {
				throw new IllegalStateException("Encrypted column registered twice: " + column.name());
			}
		}
	}

	public List<EncryptedColumn> all() {
		return Collections.unmodifiableList(new ArrayList<>(byName.values()));
	}

	public EncryptedColumn byName(String name) {
		EncryptedColumn column = byName.get(name);
		if (column == null) {
			throw new IllegalArgumentException("Unknown encrypted column");
		}
		return column;
	}

	/** Fully qualified names of every class declared as a writer by some registered column. */
	public Set<String> declaredWriters() {
		Set<String> names = new TreeSet<>();
		byName.values().forEach(c -> c.writers().forEach(w -> names.add(w.getName())));
		return names;
	}
}
