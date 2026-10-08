package com.kodicia.billing.roles.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/**
 * A read-only view of a {@code roles} row that exists ONLY so the row can be locked with a JPQL
 * {@code PESSIMISTIC_WRITE} and the {@code jakarta.persistence.lock.timeout} hint (Hibernate applies that hint to entity and
 * JPQL queries only: a native {@code select ... for update} ignored it on PostgreSQL and waited without bound, the T18
 * lesson). Never inserted, updated or deleted through JPA (immutable, no setters); every other access to roles is the JDBC
 * {@link RoleRepository}, which this mapping does not interfere with.
 */
@Entity
@Immutable
@Table(name = "roles")
public class RoleLockRow {

	@Id
	private Long id;

	@Column(name = "public_id", nullable = false, insertable = false, updatable = false)
	private UUID publicId;

	protected RoleLockRow() {
	}

	public Long getId() {
		return id;
	}

	public UUID getPublicId() {
		return publicId;
	}
}
