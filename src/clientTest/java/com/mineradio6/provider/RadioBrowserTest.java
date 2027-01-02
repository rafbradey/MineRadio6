package com.mineradio6.provider;

import com.sun.net.httpserver.HttpServer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class RadioBrowserTest {
	public static void run(HttpServer server, String base) throws Exception {
		AtomicInteger calls = new AtomicInteger();
		server.createContext("/directory", exchange -> {
			try (exchange) {
				calls.incrementAndGet();
				byte[] body = """
						[null, {"url":"bad"}, {"url":"http://test.invalid/hls","hls":true},
						 {"name":" Test FM ", "url_resolved":"", "url":"http://test.invalid/live",
						  "bitrate":"?", "countrycode":" nl ", "country":" Netherlands "},
						 {"url":"http://test.invalid/live"}, {"url":"http://test.invalid/second"}]
						""".getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.createContext("/broken", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(200, 1);
				exchange.getResponseBody().write('{');
			}
		});
		server.createContext("/unavailable", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(503, -1);
			}
		});
		CountDownLatch release = new CountDownLatch(1);
		server.createContext("/stall", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(200, 3);
				exchange.getResponseBody().write('[');
				exchange.getResponseBody().flush();
				release.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});

		RadioBrowserProvider search = new RadioBrowserProvider(
				List.of(base + "/unavailable", base + "/broken", base + "/directory"), Duration.ofSeconds(2));
		var result = search.searchByQueryAsync("Test FM").get(6, TimeUnit.SECONDS);
		if (result.hasError() || result.stations().size() != 2 || calls.get() != 2) {
			throw new AssertionError("Expected mirror fallback and name/tag deduplication: " + result);
		}
		var first = result.stations().getFirst();
		if (!first.countryCode().equals("NL") || !first.countryName().equals("Netherlands") || first.bitrate() != 128) {
			throw new AssertionError("Unexpected directory fields: " + first);
		}
		try {
			RadioBrowserProvider stalled = new RadioBrowserProvider(List.of(base + "/stall"), Duration.ofMillis(500));
			if (!stalled.searchByTagAsync("test").get(3, TimeUnit.SECONDS).hasError()) {
				throw new AssertionError("Expected timeout for stalled response body");
			}
		} finally {
			release.countDown();
		}
	}
}
