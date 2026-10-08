package com.kodicia.billing.ops;

import com.kodicia.billing.shared.PageRequests;
import java.util.Map;
import org.springframework.data.domain.Pageable;

/** The sort whitelists of the admin ops lists on top of the shared page/size/sort validation. */
public final class OpsPageRequests {

	public static final int DEFAULT_SIZE = PageRequests.DEFAULT_SIZE;
	public static final String DEFAULT_JOB_SORT = "createdAt,desc";
	public static final String DEFAULT_AUDIT_SORT = "occurredAt,desc";

	/** API field name to entity property. */
	private static final Map<String, String> JOB_SORTABLE = Map.of("createdAt", "createdAt", "updatedAt", "updatedAt",
			"nextAttemptAt", "nextAttemptAt", "attempts", "attempts", "status", "status", "type", "type");
	private static final Map<String, String> AUDIT_SORTABLE = Map.of("occurredAt", "occurredAt", "action", "action");

	private OpsPageRequests() {
	}

	public static Pageable jobs(int page, int size, String sort) {
		return PageRequests.of(page, size, sort, JOB_SORTABLE);
	}

	public static Pageable audit(int page, int size, String sort) {
		return PageRequests.of(page, size, sort, AUDIT_SORTABLE);
	}
}
