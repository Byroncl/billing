package com.kodicia.billing.transactions.webhook;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;

/**
 * Opens the connection for a webhook delivery to a fixed, already validated address. The production
 * implementation adds TLS (SNI and certificate checks against {@code serverName}); tests supply plain sockets.
 */
@FunctionalInterface
public interface SocketConnector {

	/**
	 * @param address the validated address to connect to (never resolved again)
	 * @param serverName the original host name, for SNI and certificate verification
	 */
	Socket connect(InetAddress address, int port, String serverName, int timeoutMillis) throws IOException;
}
