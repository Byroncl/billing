package com.kodicia.billing.shared;

import java.util.List;
import org.springframework.data.domain.Page;

/** Stable pagination envelope (independent from Spring's Page serialization). */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

	public static <T> PageResponse<T> from(Page<?> page, List<T> content) {
		return new PageResponse<>(content, page.getNumber(), page.getSize(), page.getTotalElements(),
				page.getTotalPages());
	}
}
