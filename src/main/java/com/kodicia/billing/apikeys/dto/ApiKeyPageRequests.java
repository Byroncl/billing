package com.kodicia.billing.apikeys.dto;

import com.kodicia.billing.shared.PageRequests;
import java.util.Map;
import org.springframework.data.domain.Pageable;

/** API keys' sort whitelist on top of the shared page/size/sort validation. */
public final class ApiKeyPageRequests {

	public static final int DEFAULT_SIZE = PageRequests.DEFAULT_SIZE;
	public static final String DEFAULT_SORT = PageRequests.DEFAULT_SORT;

	/** API field name to entity property. */
	private static final Map<String, String> SORTABLE = Map.of("name", "name", "createdAt", "createdAt",
			"expiresAt", "expiresAt", "lastUsedAt", "lastUsedAt");

	private ApiKeyPageRequests() {
	}

	public static Pageable of(int page, int size, String sort) {
		return PageRequests.of(page, size, sort, SORTABLE);
	}
}
