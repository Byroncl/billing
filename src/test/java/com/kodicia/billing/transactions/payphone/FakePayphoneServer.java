package com.kodicia.billing.transactions.payphone;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * Loopback stand-in for the Payphone API: a JDK {@link HttpServer} bound to 127.0.0.1 on a random port. Tests point
 * {@code kodicia.gateways.payphone.base-url} at {@link #baseUrl()}; nothing ever reaches the real Payphone.
 */
public final class FakePayphoneServer {

	/** What the server saw. */
	public record Received(String method, String path, Map<String, List<String>> headers, String body) {

		public String header(String name) {
			for (Map.Entry<String, List<String>> e : headers.entrySet()) {
				if (e.getKey().equalsIgnoreCase(name)) {
					return e.getValue().get(0);
				}
			}
			return null;
		}
	}

	/** What the server answers. */
	public record Reply(int status, String body) {

		public static Reply ok(String body) {
			return new Reply(200, body);
		}

		public static Reply status(int status) {
			return new Reply(status, "");
		}
	}

	private static FakePayphoneServer shared;

	private final HttpServer server;
	public final List<Received> requests = new CopyOnWriteArrayList<>();
	public volatile Function<Received, Reply> createLink = r -> Reply.ok("https://payp.page.link/aYu55");
	public volatile Function<Received, Reply> sale = r -> Reply.status(404);
	/**
	 * The reversal endpoints ({@code POST /api/Reverse/Client} and {@code /api/Reverse}). The success answer is the boolean
	 * {@code true}; failures are modelled by tests ({@code {"message": "...", "errorCode": 20}} with a 4xx, a 5xx, a 429).
	 * UNVERIFIED against the real service: this reproduces only what the public documentation says.
	 */
	public volatile Function<Received, Reply> reverse = r -> Reply.ok("true");

	public FakePayphoneServer() {
		try {
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
		server.createContext("/", this::handle);
		server.setExecutor(Executors.newCachedThreadPool(r -> {
			Thread t = new Thread(r, "fake-payphone");
			t.setDaemon(true);
			return t;
		}));
		server.start();
	}

	/** One server for the whole JVM: the Spring context caches the base URL. */
	public static synchronized FakePayphoneServer shared() {
		if (shared == null) {
			shared = new FakePayphoneServer();
		}
		return shared;
	}

	public String baseUrl() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	public void stop() {
		server.stop(0);
	}

	public void reset() {
		requests.clear();
		createLink = r -> Reply.ok("https://payp.page.link/aYu55");
		sale = r -> Reply.status(404);
		reverse = r -> Reply.ok("true");
	}

	public List<Received> reverseRequests() {
		return requests.stream().filter(r -> r.path().startsWith("/api/Reverse")).toList();
	}

	public List<Received> linkRequests() {
		return requests.stream().filter(r -> r.path().equals("/api/Links")).toList();
	}

	public List<Received> saleRequests() {
		return requests.stream().filter(r -> r.path().startsWith("/api/Sale/")).toList();
	}

	private void handle(HttpExchange exchange) throws IOException {
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		Received received = new Received(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
				Map.copyOf(exchange.getRequestHeaders()), body);
		requests.add(received);
		Reply reply;
		if (received.path().equals("/api/Links")) {
			reply = createLink.apply(received);
		}
		else if (received.path().startsWith("/api/Sale/")) {
			reply = sale.apply(received);
		}
		else if (received.path().startsWith("/api/Reverse")) {
			reply = reverse.apply(received);
		}
		else {
			reply = Reply.status(404);
		}
		byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
		if (bytes.length > 0) {
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		}
		exchange.close();
	}
}
