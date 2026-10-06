package com.kodicia.billing.transactions.webhook;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * TCP connect to the pinned address, then TLS with the ORIGINAL host name as SNI and as the name the certificate
 * must match (HTTPS endpoint identification), using the JVM trust store. The JDK HttpClient cannot do this (it
 * always resolves the name itself), which is why the connection is opened here.
 */
public class TlsSocketConnector implements SocketConnector {

	@Override
	public Socket connect(InetAddress address, int port, String serverName, int timeoutMillis) throws IOException {
		Socket raw = new Socket();
		try {
			raw.connect(new InetSocketAddress(address, port), timeoutMillis);
			raw.setSoTimeout(timeoutMillis);
			SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw,
					serverName, port, true);
			SSLParameters parameters = tls.getSSLParameters();
			parameters.setEndpointIdentificationAlgorithm("HTTPS");
			parameters.setProtocols(new String[] { "TLSv1.3", "TLSv1.2" });
			if (serverName.indexOf(':') < 0 && !serverName.matches("[0-9.]+")) {
				parameters.setServerNames(List.of(new SNIHostName(serverName)));
			}
			tls.setSSLParameters(parameters);
			tls.startHandshake();
			return tls;
		}
		catch (IOException | RuntimeException e) {
			try {
				raw.close();
			}
			catch (IOException ignored) {
				// Already failing.
			}
			throw e;
		}
	}
}
