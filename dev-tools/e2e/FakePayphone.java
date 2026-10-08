import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Fake Payphone for the dev-only end-to-end harness. JDK only, single file: {@code java FakePayphone.java [--port N] [--rate N]}.
 *
 * <p>Provider API (Bearer required, any non-empty token is accepted; the token is never logged):
 * <ul>
 *   <li>{@code POST /api/Links}: validates the documented body and answers 200 with the JSON string
 *       {@code "https://payp.page.link/e2e-<ref>"} (the real service answers a bare string; the backend accepts quoted or plain).</li>
 *   <li>{@code GET /api/Sale/client/{ref}}: 404 before the link exists, then statusCode 1 (pending), 3 (approved) or 2 (canceled).</li>
 *   <li>{@code POST /api/Reverse/Client} (T35a): reverses an APPROVED sale once (the whole amount); answers the bare JSON {@code true}, or 400
 *       {@code {message, errorCode}} for an unknown, unapproved or already reversed sale. UNVERIFIED against the real service; the
 *       same-day window is not simulated.</li>
 * </ul>
 * Control API (no auth, published on loopback only by the compose file): {@code POST /fake/approve/{ref}},
 * {@code POST /fake/cancel/{ref}}, {@code POST /fake/pending/{ref}}, {@code POST /fake/reset}, {@code GET /fake/links}.
 * {@code --rate N} answers 429 beyond N calls per minute, counted separately for the links and the sale families.
 */
public final class FakePayphone {

	private static final Map<String, Link> LINKS = new LinkedHashMap<>();
	private static final Map<String, Deque<Long>> CALLS = new LinkedHashMap<>();
	private static int rate = 0;

	private record Link(String ref, String storeId, long amount, long createdAt, int[] status, boolean[] reversed) {
	}

	public static void main(String[] args) throws Exception {
		int port = 8090;
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
				case "--port" -> port = Integer.parseInt(args[++i]);
				case "--rate" -> rate = Integer.parseInt(args[++i]);
				default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
			}
		}
		HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 64);
		server.createContext("/", FakePayphone::handle);
		server.setExecutor(Executors.newFixedThreadPool(8));
		server.start();
		System.out.println("FakePayphone listening on 0.0.0.0:" + port + (rate > 0 ? " (rate " + rate + "/min)" : ""));
	}

	private static void handle(HttpExchange ex) throws IOException {
		String method = ex.getRequestMethod();
		String path = ex.getRequestURI().getPath();
		int status;
		try {
			status = route(ex, method, path);
		}
		catch (RuntimeException e) {
			status = send(ex, 500, "{\"message\":\"fake error\"}");
		}
		// Method, path and status only: never headers, never the body.
		System.out.println(method + " " + path + " -> " + status);
	}

	private static int route(HttpExchange ex, String method, String path) throws IOException {
		if (path.equals("/api/Links") && method.equals("POST")) {
			return createLink(ex);
		}
		if (path.startsWith("/api/Sale/client/") && method.equals("GET")) {
			return saleStatus(ex, path.substring("/api/Sale/client/".length()));
		}
		if (path.equals("/api/Reverse/Client") && method.equals("POST")) {
			return reverseClient(ex);
		}
		if (path.equals("/fake/links") && method.equals("GET")) {
			return listLinks(ex);
		}
		if (path.equals("/fake/reset") && method.equals("POST")) {
			synchronized (LINKS) {
				LINKS.clear();
				CALLS.clear();
			}
			return send(ex, 200, "{\"reset\":true}");
		}
		if (path.startsWith("/fake/") && method.equals("POST")) {
			String[] parts = path.split("/");
			if (parts.length == 4) {
				int code = switch (parts[2]) {
					case "approve" -> 3;
					case "cancel" -> 2;
					case "pending" -> 1;
					default -> 0;
				};
				if (code != 0) {
					return control(ex, parts[3], code);
				}
			}
		}
		return send(ex, 404, "{\"message\":\"not found\"}");
	}

	private static int control(HttpExchange ex, String ref, int code) throws IOException {
		synchronized (LINKS) {
			Link link = LINKS.get(ref);
			if (link == null) {
				return send(ex, 404, "{\"message\":\"no such link\"}");
			}
			link.status()[0] = code;
		}
		return send(ex, 200, "{\"ref\":\"" + ref + "\",\"statusCode\":" + code + "}");
	}

	private static int listLinks(HttpExchange ex) throws IOException {
		StringBuilder sb = new StringBuilder("[");
		synchronized (LINKS) {
			boolean first = true;
			for (Link l : LINKS.values()) {
				sb.append(first ? "" : ",").append("{\"ref\":\"").append(l.ref()).append("\",\"storeId\":\"").append(l.storeId())
						.append("\",\"amount\":").append(l.amount())
							.append(",\"statusCode\":").append(l.status()[0]).append(",\"reversed\":").append(l.reversed()[0]).append('}');
				first = false;
			}
		}
		return send(ex, 200, sb.append(']').toString());
	}

	/** 401 without a bearer, 429 beyond the rate, otherwise null. */
	private static Integer guard(HttpExchange ex, String family) throws IOException {
		String auth = ex.getRequestHeaders().getFirst("Authorization");
		if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7) || auth.substring(7).isBlank()) {
			return send(ex, 401, "{\"message\":\"Unauthorized\"}");
		}
		if (rate > 0) {
			long now = System.currentTimeMillis();
			synchronized (LINKS) {
				Deque<Long> q = CALLS.computeIfAbsent(family, k -> new ArrayDeque<>());
				while (!q.isEmpty() && now - q.peekFirst() > 60_000) {
					q.pollFirst();
				}
				if (q.size() >= rate) {
					ex.getResponseHeaders().set("Retry-After", "10");
					return send(ex, 429, "{\"message\":\"Too many requests\"}");
				}
				q.addLast(now);
			}
		}
		return null;
	}

	private static int createLink(HttpExchange ex) throws IOException {
		Integer denied = guard(ex, "links");
		if (denied != null) {
			return denied;
		}
		String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		Map<String, Object> body;
		try {
			body = Json.parseObject(raw);
		}
		catch (RuntimeException e) {
			return error(ex, "The body is not valid JSON", "400", List.of("body"));
		}
		List<String> problems = new ArrayList<>();
		long amount = num(body, "amount", problems);
		long sum = num(body, "amountWithoutTax", problems) + num(body, "amountWithTax", problems) + num(body, "tax", problems)
				+ num(body, "service", problems) + num(body, "tip", problems);
		if (problems.isEmpty() && (amount <= 0 || sum != amount)) {
			problems.add("amount must be positive and equal the sum of its components");
		}
		if (!"USD".equals(body.get("currency"))) {
			problems.add("currency must be USD");
		}
		Object ref = body.get("clientTransactionId");
		if (!(ref instanceof String s) || s.isBlank() || s.length() > 15 || !s.matches("[A-Za-z0-9_-]+")) {
			problems.add("clientTransactionId is required, at most 15 characters of [A-Za-z0-9_-]");
		}
		if (!(body.get("storeId") instanceof String st) || st.isBlank()) {
			problems.add("storeId is required");
		}
		if (!(body.get("reference") instanceof String r) || r.length() > 100) {
			problems.add("reference is required, at most 100 characters");
		}
		if (!(body.get("expireIn") instanceof Long h) || h < 1 || h > 24) {
			problems.add("expireIn must be 1 to 24 (hours)");
		}
		if (!problems.isEmpty()) {
			return error(ex, "Validation failed", "400", problems);
		}
		String clientRef = (String) ref;
		synchronized (LINKS) {
			if (LINKS.containsKey(clientRef)) {
				return error(ex, "Duplicate clientTransactionId", "400", List.of("clientTransactionId already used"));
			}
			LINKS.put(clientRef, new Link(clientRef, (String) body.get("storeId"), amount, System.currentTimeMillis(), new int[] { 1 }, new boolean[] { false }));
		}
		return send(ex, 200, "\"https://payp.page.link/e2e-" + clientRef + "\"");
	}

	private static long num(Map<String, Object> body, String key, List<String> problems) {
		if (body.get(key) instanceof Long v && v >= 0) {
			return v;
		}
		problems.add(key + " must be a non-negative integer (cents)");
		return 0;
	}

	private static int error(HttpExchange ex, String message, String code, List<String> details) throws IOException {
		StringBuilder sb = new StringBuilder("{\"message\":").append(Json.quote(message)).append(",\"errorCode\":").append(code)
				.append(",\"errors\":[");
		for (int i = 0; i < details.size(); i++) {
			sb.append(i == 0 ? "" : ",").append("{\"message\":").append(Json.quote(details.get(i))).append('}');
		}
		return send(ex, 400, sb.append("]}").toString());
	}

	/**
	 * {@code POST /api/Reverse/Client}, body {@code {"clientId": ref}}: reverses the whole sale once. Success is the bare JSON boolean
	 * {@code true}; an unknown sale, a sale that is not approved or one already reversed answers 400 {@code {message, errorCode}} like
	 * the documented failures. The real service's same-day-until-20:00 window is NOT simulated (the e2e stack has no controllable
	 * clock), and nothing here is verified against the real service.
	 */
	private static int reverseClient(HttpExchange ex) throws IOException {
		Integer denied = guard(ex, "reverse");
		if (denied != null) {
			return denied;
		}
		Map<String, Object> body;
		try {
			body = Json.parseObject(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
		}
		catch (RuntimeException e) {
			return error(ex, "The body is not valid JSON", "400", List.of("body"));
		}
		if (!(body.get("clientId") instanceof String ref) || ref.isBlank()) {
			return error(ex, "clientId is required", "20", List.of("clientId"));
		}
		synchronized (LINKS) {
			Link link = LINKS.get(ref);
			if (link == null || link.status()[0] != 3 || link.reversed()[0]) {
				return error(ex, "Invalid identifier or the sale cannot be reversed", "20", List.of("clientId"));
			}
			link.reversed()[0] = true;
		}
		return send(ex, 200, "true");
	}

	private static int saleStatus(HttpExchange ex, String ref) throws IOException {
		Integer denied = guard(ex, "sale");
		if (denied != null) {
			return denied;
		}
		Link link;
		synchronized (LINKS) {
			link = LINKS.get(ref);
		}
		if (link == null) {
			return send(ex, 404, "{\"message\":\"Sale not found\",\"errorCode\":404}");
		}
		int code = link.status()[0];
		String text = code == 3 ? "Approved" : code == 2 ? "Canceled" : "Pending";
		String json = "{\"email\":null,\"cardType\":null,\"bin\":null,\"lastDigits\":null,\"deferredCode\":null,\"deferred\":false,"
				+ "\"cardBrandCode\":null,\"cardBrand\":null,\"amount\":" + link.amount() + ",\"clientTransactionId\":\"" + ref
				+ "\",\"phoneNumber\":null,\"statusCode\":" + code + ",\"transactionStatus\":\"" + text
				+ "\",\"authorizationCode\":null,\"message\":null,\"messageCode\":0,\"transactionId\":" + (code == 3 ? 700000 + Math.abs(ref.hashCode() % 100000) : 0)
				+ ",\"document\":null,\"currency\":\"USD\",\"storeName\":\"e2e\",\"reference\":null,\"transactionType\":\"Link\"}";
		return send(ex, 200, json);
	}

	private static int send(HttpExchange ex, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json");
		ex.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = ex.getResponseBody()) {
			out.write(bytes);
		}
		return status;
	}

	/** Just enough JSON for a flat object of strings, integers, booleans and nulls (the documented link body). */
	private static final class Json {

		private final String s;
		private int i;

		private Json(String s) {
			this.s = s;
		}

		static Map<String, Object> parseObject(String text) {
			Json p = new Json(text);
			p.ws();
			p.expect('{');
			Map<String, Object> map = new LinkedHashMap<>();
			p.ws();
			if (p.peek() == '}') {
				p.i++;
				return map;
			}
			while (true) {
				p.ws();
				String key = p.string();
				p.ws();
				p.expect(':');
				p.ws();
				map.put(key, p.value());
				p.ws();
				char c = p.next();
				if (c == '}') {
					break;
				}
				if (c != ',') {
					throw new IllegalArgumentException("bad json");
				}
			}
			p.ws();
			if (p.i != text.length()) {
				throw new IllegalArgumentException("trailing data");
			}
			return map;
		}

		static String quote(String v) {
			StringBuilder sb = new StringBuilder("\"");
			for (char c : v.toCharArray()) {
				if (c == '"' || c == '\\') {
					sb.append('\\').append(c);
				}
				else if (c < 0x20) {
					sb.append(' ');
				}
				else {
					sb.append(c);
				}
			}
			return sb.append('"').toString();
		}

		private Object value() {
			char c = peek();
			if (c == '"') {
				return string();
			}
			if (s.startsWith("true", i)) {
				i += 4;
				return Boolean.TRUE;
			}
			if (s.startsWith("false", i)) {
				i += 5;
				return Boolean.FALSE;
			}
			if (s.startsWith("null", i)) {
				i += 4;
				return null;
			}
			int start = i;
			while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
				i++;
			}
			String n = s.substring(start, i);
			if (n.isEmpty()) {
				throw new IllegalArgumentException("bad json");
			}
			// Integers become Long; a fractional amount stays a Double and fails the integer checks.
			return n.matches("-?\\d+") ? (Object) Long.valueOf(n) : (Object) Double.valueOf(n);
		}

		private String string() {
			expect('"');
			StringBuilder sb = new StringBuilder();
			while (true) {
				char c = next();
				if (c == '"') {
					return sb.toString();
				}
				if (c == '\\') {
					char e = next();
					switch (e) {
						case 'n' -> sb.append('\n');
						case 't' -> sb.append('\t');
						case 'u' -> {
							sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
							i += 4;
						}
						default -> sb.append(e);
					}
				}
				else {
					sb.append(c);
				}
			}
		}

		private void ws() {
			while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
				i++;
			}
		}

		private char peek() {
			if (i >= s.length()) {
				throw new IllegalArgumentException("eof");
			}
			return s.charAt(i);
		}

		private char next() {
			char c = peek();
			i++;
			return c;
		}

		private void expect(char c) {
			if (next() != c) {
				throw new IllegalArgumentException("bad json");
			}
		}
	}
}
