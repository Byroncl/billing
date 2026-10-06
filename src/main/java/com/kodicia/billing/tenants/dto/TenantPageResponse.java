package com.kodicia.billing.tenants.dto;

import java.util.List;
import org.springframework.data.domain.Page;

/** Stable pagination envelope (independent from Spring's Page serialization). */
public record TenantPageResponse(List<TenantResponse> content, int page, int size, long totalElements,
		int totalPages) {

	public static TenantPageResponse from(Page<?> page, List<TenantResponse> content) {
		return new TenantPageResponse(content, page.getNumber(), page.getSize(), page.getTotalElements(),
				page.getTotalPages());
	}
}
