package com.kodicia.billing.transactions.webhook;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/** Port for DNS resolution, so the SSRF guard is deterministic in tests (no real DNS). */
public interface HostResolver {

	/** All addresses of the host (an IP literal resolves to itself). */
	List<InetAddress> resolve(String host) throws UnknownHostException;
}
