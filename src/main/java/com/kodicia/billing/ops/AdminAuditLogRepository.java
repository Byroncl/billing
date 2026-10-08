package com.kodicia.billing.ops;

import java.util.List;
import org.springframework.data.repository.Repository;

/**
 * Deliberately NOT a {@code CrudRepository}: the audit trail is append-only, so this repository offers an insert and plain
 * reads and nothing that updates or deletes (no inherited {@code delete*}, no {@code @Modifying} query). The paged, joined
 * reads of the admin API live in {@link AdminAuditQueries}.
 */
public interface AdminAuditLogRepository extends Repository<AdminAuditLog, Long> {

	/** Inserts a new row (an entity that already has an id is never written again: it is immutable). */
	AdminAuditLog save(AdminAuditLog entry);

	List<AdminAuditLog> findAll();

	long count();
}
