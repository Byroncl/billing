package com.kodicia.billing.tenants.repository;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.dto.TenantFilter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;

/** Composable, DB-portable specifications for tenant listing. All filters are ANDed. */
public final class TenantSpecifications {

	private static final char ESCAPE = '\\';

	private TenantSpecifications() {
	}

	public static Specification<Tenant> from(TenantFilter filter) {
		List<Specification<Tenant>> specs = new ArrayList<>();
		if (filter.active() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("active"), filter.active()));
		}
		if (filter.blocked() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("blocked"), filter.blocked()));
		}
		addContains(specs, "name", filter.name());
		addContains(specs, "email", filter.email());
		addContains(specs, "slug", filter.slug());
		if (filter.createdFrom() != null) {
			specs.add((root, q, cb) -> cb.greaterThanOrEqualTo(root.<Instant>get("createdAt"), filter.createdFrom()));
		}
		if (filter.createdTo() != null) {
			specs.add((root, q, cb) -> cb.lessThanOrEqualTo(root.<Instant>get("createdAt"), filter.createdTo()));
		}
		return Specification.allOf(specs);
	}

	private static void addContains(List<Specification<Tenant>> specs, String field, String value) {
		if (value == null || value.isBlank()) {
			return;
		}
		String pattern = "%" + escapeLike(value.toLowerCase(Locale.ROOT)) + "%";
		specs.add((root, q, cb) -> cb.like(cb.lower(root.<String>get(field)), pattern, ESCAPE));
	}

	/** Escapes the escape char first, then the LIKE wildcards, so user input is matched literally. */
	static String escapeLike(String input) {
		return input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}
}
