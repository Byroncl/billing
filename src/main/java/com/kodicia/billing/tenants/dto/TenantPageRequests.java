package com.kodicia.billing.tenants.dto;

import com.kodicia.billing.shared.InvalidQueryException;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/** Validates page/size/sort input and builds a Pageable; sort fields are whitelisted. */
public final class TenantPageRequests {

	public static final int DEFAULT_SIZE = 20;
	public static final int MAX_SIZE = 100;
	public static final String DEFAULT_SORT = "createdAt,desc";

	/** API field name to entity property. */
	private static final Map<String, String> SORTABLE = Map.of("name", "name", "slug", "slug", "email", "email",
			"createdAt", "createdAt", "updatedAt", "updatedAt");

	private TenantPageRequests() {
	}

	public static Pageable of(int page, int size, String sort) {
		if (page < 0) {
			throw new InvalidQueryException("page must be >= 0");
		}
		if (size < 1 || size > MAX_SIZE) {
			throw new InvalidQueryException("size must be between 1 and " + MAX_SIZE);
		}
		String[] parts = sort.split(",", -1);
		if (parts.length > 2) {
			throw new InvalidQueryException("sort must be 'field' or 'field,asc|desc'");
		}
		String property = SORTABLE.get(parts[0].trim());
		if (property == null) {
			throw new InvalidQueryException("sort field must be one of " + SORTABLE.keySet().stream().sorted().toList());
		}
		Sort.Direction direction = Sort.Direction.ASC;
		if (parts.length == 2) {
			direction = switch (parts[1].trim().toLowerCase()) {
				case "asc" -> Sort.Direction.ASC;
				case "desc" -> Sort.Direction.DESC;
				default -> throw new InvalidQueryException("sort direction must be asc or desc");
			};
		}
		// Internal id as tie-breaker keeps paging stable.
		return PageRequest.of(page, size, Sort.by(direction, property).and(Sort.by(Sort.Direction.ASC, "id")));
	}
}
