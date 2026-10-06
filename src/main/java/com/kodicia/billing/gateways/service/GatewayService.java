package com.kodicia.billing.gateways.service;

import com.kodicia.billing.gateways.domain.DuplicateGatewayCodeException;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayNotFoundException;
import com.kodicia.billing.gateways.dto.GatewayFilter;
import com.kodicia.billing.gateways.repository.GatewayRepository;
import com.kodicia.billing.gateways.repository.GatewaySpecifications;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/** Shared catalog domain logic reused by the use cases. */
@Service
public class GatewayService {

	private final GatewayRepository repository;

	public GatewayService(GatewayRepository repository) {
		this.repository = repository;
	}

	public Gateway findOrThrow(UUID publicId) {
		return repository.findByPublicId(publicId).orElseThrow(() -> new GatewayNotFoundException(publicId));
	}

	public Page<Gateway> search(GatewayFilter filter, Pageable pageable) {
		return repository.findAll(GatewaySpecifications.from(filter), pageable);
	}

	public void assertCodeAvailable(String code) {
		if (repository.existsByCode(code)) {
			throw new DuplicateGatewayCodeException(code);
		}
	}

	public Gateway save(Gateway gateway) {
		return repository.save(gateway);
	}
}
