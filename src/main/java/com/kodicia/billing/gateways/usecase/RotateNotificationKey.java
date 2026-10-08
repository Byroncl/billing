package com.kodicia.billing.gateways.usecase;

import com.kodicia.billing.gateways.domain.NotificationUnsupportedException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.NotificationKeys;
import com.kodicia.billing.gateways.service.NotificationUrls;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Generates or ROTATES the endpoint key of a tenant gateway's provider notification URL. The new key replaces the old one in the same
 * update, so the old URL stops working at once. Only for a gateway whose adapter declares the external notification capability
 * (and that the tenant did not switch off); the lookup is scoped to the owning tenant.
 */
@Component
public class RotateNotificationKey {

	private final TenantGatewayService service;
	private final NotificationUrls urls;

	public RotateNotificationKey(TenantGatewayService service, NotificationUrls urls) {
		this.service = service;
		this.urls = urls;
	}

	/**
	 * @throws com.kodicia.billing.tenants.domain.TenantNotFoundException for an unknown tenant
	 * @throws com.kodicia.billing.gateways.domain.TenantGatewayNotFoundException for an unknown gateway or one of another tenant
	 * @throws NotificationUnsupportedException when the gateway sends no notifications for this tenant
	 */
	public TenantGateway execute(UUID tenantPublicId, UUID publicId) {
		TenantGateway tenantGateway = service.findOrThrow(tenantPublicId, publicId);
		if (!urls.supports(tenantGateway)) {
			throw new NotificationUnsupportedException();
		}
		tenantGateway.rotateNotificationKey(NotificationKeys.generate());
		return service.save(tenantGateway);
	}
}
