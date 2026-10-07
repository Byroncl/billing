package com.kodicia.billing.platform.repository;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.dto.PlatformUserFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;

/** Composable, DB-portable specifications for platform user listing; filters are ANDed. */
public final class PlatformUserSpecifications {

	private static final char ESCAPE = '\\';

	private PlatformUserSpecifications() {
	}

	public static Specification<PlatformUser> from(PlatformUserFilter filter) {
		List<Specification<PlatformUser>> specs = new ArrayList<>();
		if (filter.active() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("active"), filter.active()));
		}
		if (filter.blocked() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("blocked"), filter.blocked()));
		}
		if (filter.name() != null && !filter.name().isBlank()) {
			String pattern = pattern(filter.name());
			specs.add((root, q, cb) -> cb.or(cb.like(cb.lower(root.<String>get("firstName")), pattern, ESCAPE),
					cb.like(cb.lower(root.<String>get("lastName")), pattern, ESCAPE)));
		}
		if (filter.email() != null && !filter.email().isBlank()) {
			String pattern = pattern(filter.email());
			specs.add((root, q, cb) -> cb.like(cb.lower(root.<String>get("email")), pattern, ESCAPE));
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
