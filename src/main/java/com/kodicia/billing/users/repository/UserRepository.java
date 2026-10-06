package com.kodicia.billing.users.repository;

import com.kodicia.billing.users.domain.User;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {

	Optional<User> findByPublicIdAndTenantId(UUID publicId, Long tenantId);

	boolean existsByEmail(String email);

	boolean existsByEmailAndPublicIdNot(String email, UUID publicId);
}
