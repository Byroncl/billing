package com.kodicia.billing.apikeys.usecase;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.dto.ApiKeyFilter;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

@Component
public class ListApiKeys {

	private final ApiKeyService apiKeyService;

	public ListApiKeys(ApiKeyService apiKeyService) {
		this.apiKeyService = apiKeyService;
	}

	public Page<ApiKey> execute(UUID tenantPublicId, ApiKeyFilter filter, Pageable pageable) {
		return apiKeyService.search(tenantPublicId, filter, pageable);
	}
}
