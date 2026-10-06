package com.kodicia.billing.shared;

import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/** Validates page/size/sort input and builds a Pageable against a per-module sort whitelist. */
public final class PageRequests {

	public static final int DEFAULT_SIZE = 20;
	public static final int MAX_SIZE = 100;
	public static final String DEFAULT_SORT = "createdAt,desc";

	private PageRequests() {
	}

	/** @param sortable API field name to entity property */
	public static Pageable of(int page, int size, String sort, Map<String, String> sortable) {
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
		String property = sortable.get(parts[0].trim());
		if (property == null) {
			throw new InvalidQueryException("sort field must be one of " + sortable.keySet().stream().sorted().toList());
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
