package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.shared.PageRequests;
import java.util.Map;
import org.springframework.data.domain.Pageable;

/** Sort whitelists for the gateways module on top of the shared page/size/sort validation. */
public final class GatewayPageRequests {

	public static final int DEFAULT_SIZE = PageRequests.DEFAULT_SIZE;
	public static final String DEFAULT_SORT = PageRequests.DEFAULT_SORT;

	private static final Map<String, String> CATALOG_SORTABLE = Map.of("code", "code", "name", "name",
			"createdAt", "createdAt", "updatedAt", "updatedAt");
	private static final Map<String, String> TENANT_SORTABLE = Map.of("createdAt", "createdAt", "updatedAt",
			"updatedAt");

	private GatewayPageRequests() {
	}

	public static Pageable catalog(int page, int size, String sort) {
		return PageRequests.of(page, size, sort, CATALOG_SORTABLE);
	}

	public static Pageable tenant(int page, int size, String sort) {
		return PageRequests.of(page, size, sort, TENANT_SORTABLE);
	}
}
