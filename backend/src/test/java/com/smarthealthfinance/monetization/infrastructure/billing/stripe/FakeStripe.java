package com.smarthealthfinance.monetization.infrastructure.billing.stripe;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Servidor HTTP do JDK em 127.0.0.1 que finge ser a API da Stripe nos testes do adapter: respostas fixas por método e
 * caminho, e o registro de cada chamada (formulário decodificado, chave de idempotência, credencial). Nada sai da
 * máquina. Caminho sem resposta cadastrada devolve 404 {@code resource_missing}.
 */
final class FakeStripe implements AutoCloseable {

	record Response(int status, String body) {
	}

	/** Uma chamada recebida: o formulário já decodificado ({@code line_items[0][price]=...}). */
	record Call(String method, String path, Map<String, String> form, String idempotencyKey, String authorization) {
	}

	private static final String MISSING = "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"resource_missing\","
			+ "\"message\":\"No such\"}}";

	private final HttpServer server;

	private final Map<String, Response> responses = new ConcurrentHashMap<>();

	private final List<Call> calls = new CopyOnWriteArrayList<>();

	FakeStripe() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			String method = exchange.getRequestMethod();
			String path = exchange.getRequestURI().getPath();
			String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			String query = exchange.getRequestURI().getRawQuery();
			boolean noBody = "GET".equals(method) || "DELETE".equals(method);
			calls.add(new Call(method, path, form(noBody ? query : raw),
					exchange.getRequestHeaders().getFirst("Idempotency-Key"),
					exchange.getRequestHeaders().getFirst("Authorization")));
			Response response = responses.getOrDefault(method + " " + path, new Response(404, MISSING));
			byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(response.status(), bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		server.start();
	}

	String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	void on(String method, String path, int status, String body) {
		responses.put(method + " " + path, new Response(status, body));
	}

	List<Call> calls(String method, String path) {
		return calls.stream().filter(call -> call.method().equals(method) && call.path().equals(path)).toList();
	}

	/** A única chamada a este método e caminho; falha se houve zero ou mais de uma. */
	Call only(String method, String path) {
		List<Call> found = calls(method, path);
		if (found.size() != 1) {
			throw new AssertionError("expected one " + method + " " + path + " but got " + found.size());
		}
		return found.get(0);
	}

	@Override
	public void close() {
		server.stop(0);
	}

	private static Map<String, String> form(String raw) {
		Map<String, String> form = new LinkedHashMap<>();
		if (raw == null || raw.isBlank()) {
			return form;
		}
		for (String pair : raw.split("&")) {
			int equals = pair.indexOf('=');
			String key = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), StandardCharsets.UTF_8);
			String value = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
			form.put(key, value);
		}
		return form;
	}

}
