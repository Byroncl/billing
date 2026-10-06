package com.kodicia.billing.users.repository;

import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.dto.UserFilter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;

/** Composable, DB-portable specifications for user listing. Always scoped to one tenant; filters are ANDed. */
public final class UserSpecifications {

	private static final char ESCAPE = '\\';

	private UserSpecifications() {
	}

	public static Specification<User> from(Long tenantId, UserFilter filter) {
		List<Specification<User>> specs = new ArrayList<>();
		specs.add((root, q, cb) -> cb.equal(root.<Long>get("tenantId"), tenantId));
		if (filter.active() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("active"), filter.active()));
		}
		if (filter.blocked() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("blocked"), filter.blocked()));
		}
		if (filter.name() != null && !filter.name().isBlank()) {
			String pattern = pattern(filter.name());
			specs.add((root, q, cb) -> cb.or(
					cb.like(cb.lower(root.<String>get("firstName")), pattern, ESCAPE),
					cb.like(cb.lower(root.<String>get("lastName")), pattern, ESCAPE)));
		}
		if (filter.email() != null && !filter.email().isBlank()) {
			String pattern = pattern(filter.email());
			specs.add((root, q, cb) -> cb.like(cb.lower(root.<String>get("email")), pattern, ESCAPE));
		}
		if (filter.createdFrom() != null) {
			specs.add((root, q, cb) -> cb.greaterThanOrEqualTo(root.<Instant>get("createdAt"), filter.createdFrom()));
		}
		if (filter.createdTo() != null) {
			specs.add((root, q, cb) -> cb.lessThanOrEqualTo(root.<Instant>get("createdAt"), filter.createdTo()));
		}
		return Specification.allOf(specs);
	}

	private static String pattern(String value) {
		return "%" + escapeLike(value.toLowerCase(Locale.ROOT)) + "%";
	}

	/** Escapes the escape char first, then the LIKE wildcards, so user input is matched literally. */
	static String escapeLike(String input) {
		return input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}
}
