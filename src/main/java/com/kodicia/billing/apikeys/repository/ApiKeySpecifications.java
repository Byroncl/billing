package com.kodicia.billing.apikeys.repository;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.dto.ApiKeyFilter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.jpa.domain.Specification;

/** Composable, DB-portable specifications for API key listing. Always scoped to one tenant; filters are ANDed. */
public final class ApiKeySpecifications {

	private static final char ESCAPE = '\\';

	private ApiKeySpecifications() {
	}

	public static Specification<ApiKey> from(Long tenantId, ApiKeyFilter filter) {
		Instant now = Instant.now();
		List<Specification<ApiKey>> specs = new ArrayList<>();
		specs.add((root, q, cb) -> cb.equal(root.<Long>get("tenantId"), tenantId));
		if (filter.active() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("active"), filter.active()));
		}
		if (filter.name() != null && !filter.name().isBlank()) {
			String pattern = "%" + escapeLike(filter.name().toLowerCase(Locale.ROOT)) + "%";
			specs.add((root, q, cb) -> cb.like(cb.lower(root.<String>get("name")), pattern, ESCAPE));
		}
		if (filter.scope() != null) {
			specs.add((root, q, cb) -> cb.isMember(filter.scope(), root.<Set<ApiKeyScope>>get("scopes")));
		}
		if (filter.expired() != null) {
			if (filter.expired()) {
				specs.add((root, q, cb) -> cb.and(cb.isNotNull(root.get("expiresAt")),
						cb.lessThanOrEqualTo(root.<Instant>get("expiresAt"), now)));
			} else {
				specs.add((root, q, cb) -> cb.or(cb.isNull(root.get("expiresAt")),
						cb.greaterThan(root.<Instant>get("expiresAt"), now)));
			}
		}
		return Specification.allOf(specs);
	}

	/** Escapes the escape char first, then the LIKE wildcards, so user input is matched literally. */
	static String escapeLike(String input) {
		return input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}
}
