package com.kodicia.billing.platform.dto;

import com.kodicia.billing.shared.PageRequests;
import java.util.Map;
import org.springframework.data.domain.Pageable;

/** Platform users' sort whitelist on top of the shared page/size/sort validation (the hash is never sortable). */
public final class PlatformUserPageRequests {

	public static final int DEFAULT_SIZE = PageRequests.DEFAULT_SIZE;
	public static final String DEFAULT_SORT = PageRequests.DEFAULT_SORT;

	/** API field name to entity property. */
	private static final Map<String, String> SORTABLE = Map.of("firstName", "firstName", "lastName", "lastName",
			"email", "email", "createdAt", "createdAt", "updatedAt", "updatedAt");

	private PlatformUserPageRequests() {
	}

	public static Pageable of(int page, int size, String sort) {
		return PageRequests.of(page, size, sort, SORTABLE);
	}
}
