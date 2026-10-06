package com.kodicia.billing.gateways.repository;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.dto.GatewayFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;

/** Composable, DB-portable specifications for catalog listing; filters are ANDed. */
public final class GatewaySpecifications {

	private static final char ESCAPE = '\\';

	private GatewaySpecifications() {
	}

	public static Specification<Gateway> from(GatewayFilter filter) {
		List<Specification<Gateway>> specs = new ArrayList<>();
		if (filter.active() != null) {
			specs.add((root, q, cb) -> cb.equal(root.<Boolean>get("active"), filter.active()));
		}
		if (filter.code() != null && !filter.code().isBlank()) {
			String pattern = pattern(filter.code());
			specs.add((root, q, cb) -> cb.like(cb.lower(root.<String>get("code")), pattern, ESCAPE));
		}
		if (filter.name() != null && !filter.name().isBlank()) {
			String pattern = pattern(filter.name());
			specs.add((root, q, cb) -> cb.like(cb.lower(root.<String>get("name")), pattern, ESCAPE));
		}
		return Specification.allOf(specs);
	}

	static String pattern(String value) {
		return "%" + escapeLike(value.toLowerCase(Locale.ROOT)) + "%";
	}

	/** Escapes the escape char first, then the LIKE wildcards, so user input is matched literally. */
	static String escapeLike(String input) {
		return input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}
}
