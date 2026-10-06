package com.kodicia.billing.transactions.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The wire behaviour of the sender against a loopback server (no real network, no TLS: the connector is the seam
 * where production adds TLS). The sender itself never decides whether an address is allowed.
 */
class PinnedHttpsWebhookSenderTest {

	/** What the fake connector was asked to connect to. */
	record Connect(InetAddress address, int port, String serverName) {
	}

	private ServerSocket server;
	private final List<Connect> connects = new CopyOnWriteArrayList<>();
	private final AtomicInteger accepted = new AtomicInteger();
	private final List<byte[]> received = new CopyOnWriteArrayList<>();
	private volatile Consumer<Socket> script = s -> {
	};

	@BeforeEach
	void startServer() throws IOException {
		server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
		Thread t = new Thread(() -> {
			while (!server.isClosed()) {
				try {
					Socket s = server.accept();
					accepted.incrementAndGet();
					Thread handler = new Thread(() -> {
						try (s) {
							script.accept(s);
						}
						catch (IOException | RuntimeException ignored) {
							// The client hung up: expected in the timeout and size-cap tests.
						}
					});
					handler.setDaemon(true);
					handler.start();
				}
				catch (IOException e) {
					return;
				}
			}
		});
		t.setDaemon(true);
		t.start();
	}

	@AfterEach
	void stopServer() throws IOException {
		server.close();
	}

	private PinnedHttpsWebhookSender sender(Duration connect, Duration request, int maxResponseBytes) {
		WebhookProperties props = new WebhookProperties(false, 8, connect, request, maxResponseBytes);
		SocketConnector connector = (address, port, serverName, timeoutMillis) -> {
			connects.add(new Connect(address, port, serverName));
			Socket socket = new Socket();
			socket.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()),
					timeoutMillis);
			return socket;
		};
		return new PinnedHttpsWebhookSender(props, connector);
	}

	private PinnedHttpsWebhookSender sender() {
		return sender(Duration.ofSeconds(3), Duration.ofSeconds(5), 8192);
	}

	private static WebhookRequest request(String url, InetAddress pinned, byte[] body) {
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("Content-Type", "application/json");
		headers.put("Kodicia-Event-Id", "evt-1");
		headers.put("Kodicia-Signature", "t=1,v1=abc");
		return new WebhookRequest(WebhookTarget.parse(url), pinned, headers, body);
	}

	private static InetAddress pinned() throws IOException {
		return InetAddress.getByAddress("ignored", new byte[] { 93, (byte) 184, (byte) 216, 34 });
	}

	/** Reads one request (headers plus Content-Length bytes) and records it. */
	private void readRequest(Socket s) throws IOException {
		InputStream in = s.getInputStream();
		ByteArrayOutputStream all = new ByteArrayOutputStream();
		int matched = 0;
		byte[] end = "\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
		while (matched < 4) {
			int b = in.read();
			if (b < 0) {
				return;
			}
			all.write(b);
			matched = b == end[matched] ? matched + 1 : (b == end[0] ? 1 : 0);
		}
		String head = all.toString(StandardCharsets.ISO_8859_1);
		int length = 0;
		for (String line : head.split("\r\n")) {
			if (line.toLowerCase().startsWith("content-length:")) {
				length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
			}
		}
		all.write(in.readNBytes(length));
		received.add(all.toByteArray());
	}

	private void respond(Socket s, String status, String extra, String body) throws IOException {
		OutputStream out = s.getOutputStream();
		out.write(("HTTP/1.1 " + status + "\r\n" + extra + "Content-Length: " + body.length() + "\r\n\r\n" + body)
				.getBytes(StandardCharsets.ISO_8859_1));
		out.flush();
	}

	@Test
	void sendsTheExactBytesWithOriginalHostAndConnectsToThePinnedAddress() throws Exception {
		script = s -> {
			try {
				readRequest(s);
				respond(s, "204 No Content", "", "");
			}
			catch (IOException e) {
				throw new IllegalStateException(e);
			}
		};
		byte[] body = "{\"a\":\"é\",\"n\":1}".getBytes(StandardCharsets.UTF_8);
		InetAddress pinned = pinned();

		WebhookSendResult result = sender().send(request("https://hooks.example.com:8443/in/x?k=v", pinned, body));

		assertThat(result).isEqualTo(WebhookSendResult.response(204));
		assertThat(connects).containsExactly(new Connect(pinned, 8443, "hooks.example.com"));
		String raw = new String(received.get(0), StandardCharsets.ISO_8859_1);
		assertThat(raw).startsWith("POST /in/x?k=v HTTP/1.1\r\n");
		assertThat(raw).contains("\r\nHost: hooks.example.com:8443\r\n");
		assertThat(raw).contains("\r\nContent-Type: application/json\r\n");
		assertThat(raw).contains("\r\nKodicia-Event-Id: evt-1\r\n");
		assertThat(raw).contains("\r\nKodicia-Signature: t=1,v1=abc\r\n");
		assertThat(raw).contains("\r\nContent-Length: " + body.length + "\r\n");
		assertThat(raw).containsIgnoringCase("\r\nConnection: close\r\n");
		byte[] sent = received.get(0);
		byte[] tail = java.util.Arrays.copyOfRange(sent, sent.length - body.length, sent.length);
		assertThat(tail).as("body bytes are written verbatim").isEqualTo(body);
	}

	@Test
	void redirectsAreReportedAndNeverFollowed() throws Exception {
		script = s -> {
			try {
				readRequest(s);
				respond(s, "302 Found", "Location: https://evil.example.org/steal\r\n", "");
			}
			catch (IOException e) {
				throw new IllegalStateException(e);
			}
		};

		WebhookSendResult result = sender().send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' }));

		assertThat(result).isEqualTo(WebhookSendResult.response(302));
		assertThat(connects).hasSize(1);
		Thread.sleep(150);
		assertThat(accepted.get()).as("no second connection (no redirect followed)").isEqualTo(1);
	}

	@Test
	void serverErrorsAreReturnedAsStatusCodes() throws Exception {
		script = s -> {
			try {
				readRequest(s);
				respond(s, "503 Service Unavailable", "", "overloaded");
			}
			catch (IOException e) {
				throw new IllegalStateException(e);
			}
		};
		assertThat(sender().send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' })))
				.isEqualTo(WebhookSendResult.response(503));
	}

	@Test
	void aServerThatNeverAnswersTimesOutAtTheRequestDeadline() throws Exception {
		script = s -> {
			try {
				readRequest(s);
				Thread.sleep(5_000);
			}
			catch (IOException | InterruptedException ignored) {
				// Client closed the connection.
			}
		};
		long start = System.nanoTime();
		WebhookSendResult result = sender(Duration.ofSeconds(1), Duration.ofMillis(400), 8192)
				.send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' }));
		long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

		assertThat(result).isEqualTo(WebhookSendResult.timeout());
		assertThat(elapsedMs).isBetween(300L, 2_500L);
	}

	@Test
	void aServerDrippingBytesCannotStretchTheTotalDeadline() throws Exception {
		script = s -> {
			try {
				readRequest(s);
				OutputStream out = s.getOutputStream();
				for (int i = 0; i < 100; i++) {
					out.write('H');
					out.flush();
					Thread.sleep(100);
				}
			}
			catch (IOException | InterruptedException ignored) {
				// Client closed the connection.
			}
		};
		long start = System.nanoTime();
		WebhookSendResult result = sender(Duration.ofSeconds(1), Duration.ofMillis(500), 1_000_000)
				.send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' }));
		long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

		assertThat(result).isEqualTo(WebhookSendResult.timeout());
		assertThat(elapsedMs).isLessThan(2_500L);
	}

	@Test
	void aResponseLargerThanTheCapIsAbortedWithoutReadingItAll() throws Exception {
		AtomicInteger written = new AtomicInteger();
		script = s -> {
			try {
				readRequest(s);
				OutputStream out = s.getOutputStream();
				byte[] chunk = new byte[1024];
				java.util.Arrays.fill(chunk, (byte) 'x');
				for (int i = 0; i < 4_000; i++) {
					out.write(chunk);
					written.addAndGet(chunk.length);
				}
			}
			catch (IOException ignored) {
				// The client aborted: that is the point.
			}
		};
		WebhookSendResult result = sender(Duration.ofSeconds(1), Duration.ofSeconds(5), 2048)
				.send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' }));

		assertThat(result).as("a status line that never ends is a protocol failure")
				.isEqualTo(WebhookSendResult.connectionError());
		assertThat(written.get()).as("the sender stopped reading long before the 4 MB stream ended")
				.isLessThan(4_000 * 1024);
	}

	@Test
	void aHugeBodyAfterAValidStatusLineIsNotReadAtAll() throws Exception {
		script = s -> {
			try {
				readRequest(s);
				OutputStream out = s.getOutputStream();
				out.write("HTTP/1.1 200 OK\r\nContent-Length: 99999999\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
				out.flush();
				Thread.sleep(3_000);
			}
			catch (IOException | InterruptedException ignored) {
				// Client closed the connection.
			}
		};
		long start = System.nanoTime();
		WebhookSendResult result = sender().send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' }));

		assertThat(result).isEqualTo(WebhookSendResult.response(200));
		assertThat(Duration.ofNanos(System.nanoTime() - start)).as("the body is ignored, not awaited")
				.isLessThan(Duration.ofSeconds(2));
	}

	@Test
	void garbageResponsesAreProtocolFailures() throws Exception {
		List<String> answers = new ArrayList<>(List.of("garbage\r\n\r\n", "HTTP/1.1 abc OK\r\n\r\n",
				"HTTP/1.1 99 X\r\n\r\n", "HTTP/1.1 700 X\r\n\r\n", "\r\n\r\n"));
		for (String answer : answers) {
			script = s -> {
				try {
					readRequest(s);
					s.getOutputStream().write(answer.getBytes(StandardCharsets.ISO_8859_1));
					s.getOutputStream().flush();
				}
				catch (IOException e) {
					throw new IllegalStateException(e);
				}
			};
			assertThat(sender().send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' })))
					.as(answer).isEqualTo(WebhookSendResult.connectionError());
		}
	}

	@Test
	void aClosedConnectionBeforeAnyResponseIsAConnectionError() throws Exception {
		script = s -> {
			try {
				readRequest(s);
			}
			catch (IOException e) {
				throw new IllegalStateException(e);
			}
		};
		assertThat(sender().send(request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' })))
				.isEqualTo(WebhookSendResult.connectionError());
	}

	@Test
	void connectFailuresAreConnectionErrorsAndTimeoutsAreTimeouts() throws Exception {
		WebhookProperties props = WebhookProperties.defaults();
		WebhookRequest request = request("https://hooks.example.com/x", pinned(), new byte[] { '{', '}' });

		assertThat(new PinnedHttpsWebhookSender(props, (a, p, n, t) -> {
			throw new java.net.ConnectException("refused: https://hooks.example.com/secret-path");
		}).send(request)).isEqualTo(WebhookSendResult.connectionError());

		assertThat(new PinnedHttpsWebhookSender(props, (a, p, n, t) -> {
			throw new java.net.SocketTimeoutException("connect timed out");
		}).send(request)).isEqualTo(WebhookSendResult.timeout());

		assertThat(new PinnedHttpsWebhookSender(props, (a, p, n, t) -> {
			throw new javax.net.ssl.SSLHandshakeException("bad certificate for hooks.example.com");
		}).send(request)).isEqualTo(WebhookSendResult.connectionError());
	}

	@Test
	void theResultNeverCarriesExceptionTextOrTheRequest() {
		assertThat(WebhookSendResult.connectionError().toString()).doesNotContain("hooks");
		WebhookRequest request = request("https://hooks.example.com/tok-123", InetAddress.getLoopbackAddress(),
				"{\"secretbody\":1}".getBytes(StandardCharsets.UTF_8));
		assertThat(request.toString()).doesNotContain("tok-123").doesNotContain("secretbody")
				.doesNotContain("t=1,v1=abc");
	}
}
