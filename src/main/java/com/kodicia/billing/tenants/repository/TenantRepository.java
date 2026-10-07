package com.kodicia.billing.tenants.repository;

import com.kodicia.billing.tenants.domain.Tenant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface TenantRepository extends JpaRepository<Tenant, Long>, JpaSpecificationExecutor<Tenant> {

	/** Tenant counts by flag: {@code inactive} is {@code !active}; {@code blocked} is independent of it. */
	record FlagCounts(long total, long active, long inactive, long blocked) {
	}

	/** One aggregate statement over all tenants, independent of how many there are. */
	@Query("select new com.kodicia.billing.tenants.repository.TenantRepository$FlagCounts(count(t), "
			+ "coalesce(sum(case when t.active = true then 1L else 0L end), 0L), "
			+ "coalesce(sum(case when t.active = false then 1L else 0L end), 0L), "
			+ "coalesce(sum(case when t.blocked = true then 1L else 0L end), 0L)) from Tenant t")
	FlagCounts countFlags();

	Optional<Tenant> findBySlug(String slug);

	Optional<Tenant> findByPublicId(UUID publicId);

	boolean existsBySlug(String slug);

	boolean existsByEmail(String email);

	boolean existsByEmailAndPublicIdNot(String email, UUID publicId);
}
