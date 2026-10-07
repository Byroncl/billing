package com.kodicia.billing.transactions.domain;

/** Who or what caused a status change. */
public enum Source {

	/** The checkout widget's own request (pay: the transaction and its payment link). */
	WIDGET,
	/** A background job run by the outbox worker (CHARGE, VERIFY). */
	WORKER,
	/** An on-demand status query to the provider (the widget polling the result). */
	PROVIDER_QUERY,
	/** A notification from the provider (not used until the notification endpoint exists). */
	NOTIFICATION,
	/** The platform itself: job exhaustion and safety nets, reconciliation. */
	SYSTEM
}
