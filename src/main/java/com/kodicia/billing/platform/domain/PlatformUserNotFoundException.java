package com.kodicia.billing.platform.domain;

import java.util.UUID;

public class PlatformUserNotFoundException extends RuntimeException {

	public PlatformUserNotFoundException(UUID id) {
		super("Platform user not found: " + id);
	}
}
