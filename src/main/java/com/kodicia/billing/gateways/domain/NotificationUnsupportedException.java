package com.kodicia.billing.gateways.domain;

/**
 * A notification key was requested for a gateway whose adapter does not declare the external notification capability, or whose
 * tenant switched it off. ONE fixed sentence (answered as 422): it names neither the provider nor the capability.
 */
public class NotificationUnsupportedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public static final String MESSAGE = "This gateway does not send notifications for this tenant.";

	public NotificationUnsupportedException() {
		super(MESSAGE);
	}
}
