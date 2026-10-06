package com.kodicia.billing.transactions.webhook;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal HTTP/1.1 POST over a connection to a pinned, already validated address. Written by hand over a socket
 * (instead of the JDK HttpClient) because the client always re-resolves the host name, which would reopen the DNS
 * rebinding hole the validation closes.
 *
 * <ul>
 * <li>Redirects are never followed: a 3xx is just a status code.</li>
 * <li>One total deadline covers connect, TLS, write and read; each read is bounded by the time left, so a server
 * that drips bytes cannot stretch it.</li>
 * <li>Only the status line is read (capped at {@code max-response-bytes}); the response body is ignored and the
 * connection is closed.</li>
 * <li>No exception text, URL or header ever leaves this class.</li>
 * </ul>
 */
public class PinnedHttpsWebhookSender implements WebhookSender {

	private static final Pattern STATUS_LINE = Pattern.compile("HTTP/1\\.[01] (\\d{3})(?: .*)?");
	private static final Set<String> MANAGED_HEADERS = Set.of("host", "content-length", "connection");

	private final WebhookProperties properties;
	private final SocketConnector connector;

	public PinnedHttpsWebhookSender(WebhookProperties properties, SocketConnector connector) {
		this.properties = properties;
		this.connector = connector;
	}

	@Override
	public WebhookSendResult send(WebhookRequest request) {
		byte[] head;
		try {
			head = head(request);
		}
		catch (IllegalArgumentException e) {
			return WebhookSendResult.connectionError();
		}
		long deadline = System.nanoTime() + properties.requestTimeout().toNanos();
		Socket socket = null;
		try {
			int connectMillis = (int) Math.min(properties.connectTimeout().toMillis(), remainingMillis(deadline));
			if (connectMillis <= 0) {
				return WebhookSendResult.timeout();
			}
			socket = connector.connect(request.address(), request.target().port(), request.target().host(),
					connectMillis);
			socket.setSoTimeout(positive(remainingMillis(deadline)));
			OutputStream out = socket.getOutputStream();
			out.write(head);
			out.write(request.body());
			out.flush();
			return readStatus(socket, deadline);
		}
		catch (SocketTimeoutException e) {
			return WebhookSendResult.timeout();
		}
		catch (IOException | RuntimeException e) {
			return WebhookSendResult.connectionError();
		}
		finally {
			if (socket != null) {
				try {
					socket.close();
				}
				catch (IOException ignored) {
					// Nothing left to clean up.
				}
			}
		}
	}

	private WebhookSendResult readStatus(Socket socket, long deadline) throws IOException {
		InputStream in = socket.getInputStream();
		byte[] buffer = new byte[Math.min(properties.maxResponseBytes(), 1024)];
		byte[] line = new byte[properties.maxResponseBytes()];
		int length = 0;
		while (true) {
			long left = remainingMillis(deadline);
			if (left <= 0) {
				return WebhookSendResult.timeout();
			}
			socket.setSoTimeout(positive(left));
			int read = in.read(buffer, 0, Math.min(buffer.length, line.length - length));
			if (read < 0) {
				return WebhookSendResult.connectionError();
			}
			System.arraycopy(buffer, 0, line, length, read);
			length += read;
			int end = indexOfCrlf(line, length);
			if (end >= 0) {
				return parseStatus(new String(line, 0, end, StandardCharsets.ISO_8859_1));
			}
			if (length >= line.length) {
				return WebhookSendResult.connectionError();
			}
		}
	}

	private static WebhookSendResult parseStatus(String statusLine) {
		Matcher m = STATUS_LINE.matcher(statusLine);
		if (!m.matches()) {
			return WebhookSendResult.connectionError();
		}
		int status = Integer.parseInt(m.group(1));
		return status >= 100 && status <= 599 ? WebhookSendResult.response(status)
				: WebhookSendResult.connectionError();
	}

	private static int indexOfCrlf(byte[] data, int length) {
		for (int i = 0; i + 1 < length; i++) {
			if (data[i] == '\r' && data[i + 1] == '\n') {
				return i;
			}
		}
		return -1;
	}

	private static byte[] head(WebhookRequest request) {
		StringBuilder sb = new StringBuilder(256);
		sb.append("POST ").append(request.target().pathAndQuery()).append(" HTTP/1.1\r\n");
		sb.append("Host: ").append(request.target().hostHeader()).append("\r\n");
		for (Map.Entry<String, String> header : request.headers().entrySet()) {
			String name = header.getKey();
			String value = header.getValue();
			if (MANAGED_HEADERS.contains(name.toLowerCase(java.util.Locale.ROOT))) {
				continue;
			}
			if (illegal(name) || illegal(value)) {
				throw new IllegalArgumentException("Illegal header");
			}
			sb.append(name).append(": ").append(value).append("\r\n");
		}
		sb.append("Content-Length: ").append(request.body().length).append("\r\n");
		sb.append("Connection: close\r\n\r\n");
		return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
	}

	private static boolean illegal(String s) {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\r' || c == '\n' || c == 0 || c > 0xff) {
				return true;
			}
		}
		return false;
	}

	private static long remainingMillis(long deadlineNanos) {
		return (deadlineNanos - System.nanoTime()) / 1_000_000L;
	}

	/** SO_TIMEOUT 0 means "forever": never pass it. */
	private static int positive(long millis) throws SocketTimeoutException {
		if (millis <= 0) {
			throw new SocketTimeoutException();
		}
		return (int) Math.min(millis, Integer.MAX_VALUE);
	}
}
