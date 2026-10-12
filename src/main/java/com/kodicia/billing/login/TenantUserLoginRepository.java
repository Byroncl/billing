package com.kodicia.billing.login;

import com.kodicia.billing.users.domain.User;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * The two operations tenant login needs on the existing {@code users} table, kept in the login module so the users
 * module stays untouched.
 */
public interface TenantUserLoginRepository extends Repository<User, Long> {

	/** Exact match on the stored email (the users module stores it as given). */
	Optional<User> findByEmail(String email);

	/** The user of a portal session (login and refresh); the public id never changes. */
	Optional<User> findByPublicId(java.util.UUID publicId);

	/** Does not touch the version, so a concurrent login never conflicts with an administrative update. */
	@Transactional
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update User u set u.lastLoginAt = :at where u.id = :id")
	void recordLogin(@Param("id") Long id, @Param("at") Instant at);
}
