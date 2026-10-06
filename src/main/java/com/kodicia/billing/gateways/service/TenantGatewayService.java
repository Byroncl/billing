package com.kodicia.billing.gateways.service;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayAlreadyEnabledException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.domain.TenantGatewayNotFoundException;
import com.kodicia.billing.gateways.dto.TenantGatewayFilter;
import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import com.kodicia.billing.gateways.repository.TenantGatewaySpecifications;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Shared tenant-gateway logic. Every lookup is scoped to the owning tenant; credentials are encrypted here. */
@Service
public class TenantGatewayService {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();
	private static final TypeReference<Map<String, Object>> CREDENTIALS_TYPE = new TypeReference<>() {
	};

	private final TenantGatewayRepository repository;
	private final GatewayService gatewayService;
	private final TenantService tenantService;
	private final CredentialsCipher cipher;

	public TenantGatewayService(TenantGatewayRepository repository, GatewayService gatewayService,
			TenantService tenantService, CredentialsCipher cipher) {
		this.repository = repository;
		this.gatewayService = gatewayService;
		this.tenantService = tenantService;
		this.cipher = cipher;
	}

	/** Resolves a tenant public id to its internal id; throws TenantNotFoundException if unknown. */
	public Long resolveTenantId(UUID tenantPublicId) {
		return tenantService.internalIdOf(tenantPublicId);
	}

	public Gateway findGatewayOrThrow(UUID gatewayPublicId) {
		return gatewayService.findOrThrow(gatewayPublicId);
	}

	/** Finds an entry under its own tenant; an entry of another tenant is reported as not found. */
	public TenantGateway findOrThrow(UUID tenantPublicId, UUID publicId) {
		Long tenantId = resolveTenantId(tenantPublicId);
		return repository.findByPublicIdAndTenantId(publicId, tenantId)
				.orElseThrow(() -> new TenantGatewayNotFoundException(publicId));
	}

	public Page<TenantGateway> search(UUID tenantPublicId, TenantGatewayFilter filter, Pageable pageable) {
		Long tenantId = resolveTenantId(tenantPublicId);
		return repository.findAll(TenantGatewaySpecifications.from(tenantId, filter), pageable);
	}

	public void assertNotEnabled(Long tenantId, Gateway gateway) {
		if (repository.existsByTenantIdAndGatewayId(tenantId, gateway.getId())) {
			throw new GatewayAlreadyEnabledException(gateway.getCode());
		}
	}

	/** Serializes the credentials to JSON and encrypts them. */
	public String encrypt(Map<String, Object> credentials) {
		return cipher.encrypt(MAPPER.writeValueAsString(credentials));
	}

	/** Decrypts an entry's credentials; for internal consumers only, never exposed by the API. */
	public Map<String, Object> decryptCredentials(TenantGateway tenantGateway) {
		return MAPPER.readValue(cipher.decrypt(tenantGateway.getCredentialsEncrypted()), CREDENTIALS_TYPE);
	}

	public TenantGateway save(TenantGateway tenantGateway) {
		return repository.save(tenantGateway);
	}
}
