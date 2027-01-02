package com.mineradio6.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mineradio6.config.RadioStation;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Free, zero-login discovery of 40,000+ live worldwide MP3 radio stations via Radio Browser API.
 */
public final class RadioBrowserProvider {
	private static final Logger LOGGER = LoggerFactory.getLogger("MineRadio6");
	private static final Pattern WHITESPACE = Pattern.compile("\\s+");
	private static final int[][] PALETTES = {
			{ 0xFFFF3FA4, 0xFF8E24AA, 0xFFFFE66D },
			{ 0xFF1DB98A, 0xFF0E4D64, 0xFF72F2C8 },
			{ 0xFF2B6CF6, 0xFF4F1D9E, 0xFF66E4FF },
			{ 0xFFE8483C, 0xFF7D1828, 0xFFFFB86C },
			{ 0xFFE7A23C, 0xFF4A3114, 0xFFFFF3C4 },
			{ 0xFF3E4E6E, 0xFF151C2B, 0xFF52E5A8 }
	};

	public record DiscoveredStation(
			String name,
			String genre,
			String countryCode,
			String countryName,
			int bitrate,
			String streamUrl,
			String imageUrl
	) {
		public DiscoveredStation(
				String name,
				String genre,
				String countryCode,
				String countryName,
				int bitrate,
				String streamUrl
		) {
			this(name, genre, countryCode, countryName, bitrate, streamUrl, "");
		}

		public String safeImageUrl() {
			return this.imageUrl == null ? "" : this.imageUrl.trim();
		}

		public RadioStation toRadioStation() {
			String cleanName = this.name.length() > 22 ? this.name.substring(0, 22).trim() : this.name.trim();
			String upper = cleanName.toUpperCase(Locale.ROOT);
			String[] words = WHITESPACE.split(upper, 3);
			String top = words.length > 0 ? trimWord(words[0], 7) : "RADIO";
			String bot = words.length > 1 ? trimWord(words[1], 7) : (this.countryCode.isBlank() ? "FM" : this.countryCode);
			long hash = Math.abs((long) (cleanName + this.streamUrl).hashCode());
			int[] p = PALETTES[(int) (hash % PALETTES.length)];
			return new RadioStation(
					"rb_" + hash,
					upper,
					this.genre.isBlank() ? "Live Internet Radio" : this.genre,
					top,
					bot,
					this.streamUrl,
					p[0],
					p[1],
					p[2],
					safeImageUrl()
			);
		}

		private static String trimWord(String s, int max) {
			return s.length() <= max ? s : s.substring(0, max);
		}
	}

	public record SearchResult(List<DiscoveredStation> stations, String errorMessage) {
		public boolean hasError() {
			return this.errorMessage != null && !this.errorMessage.isBlank();
		}
	}

	private final List<String> mirrors;
	private final Duration requestTimeout;
	private volatile boolean closed;
	private final ExecutorService httpExecutor = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "MineRadio6-Directory");
		t.setDaemon(true);
		return t;
	});
	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(6))
			.executor(this.httpExecutor)
			.build();

	public RadioBrowserProvider() {
		this(List.of(
				"https://de1.api.radio-browser.info",
				"https://fi1.api.radio-browser.info",
				"https://at1.api.radio-browser.info"
		), Duration.ofSeconds(7));
	}

	RadioBrowserProvider(List<String> mirrors, Duration requestTimeout) {
		this.mirrors = List.copyOf(mirrors);
		this.requestTimeout = requestTimeout;
	}

	public void shutdown() {
		this.closed = true;
		this.httpExecutor.shutdownNow();
	}

	public CompletableFuture<SearchResult> searchByTagAsync(String tag) {
		if (tag == null || tag.isBlank()) {
			return CompletableFuture.completedFuture(new SearchResult(List.of(), "Choose a genre."));
		}
		String enc = URLEncoder.encode(tag.trim().toLowerCase(Locale.ROOT), StandardCharsets.UTF_8);
		String path = "/json/stations/search?tag=" + enc + "&codec=MP3&hidebroken=true&limit=16&order=clickcount&reverse=true";
		return queryMirrorsAsync(path);
	}

	public CompletableFuture<SearchResult> searchByQueryAsync(String query) {
		String trimmed = query == null ? "" : query.trim();
		if (trimmed.isEmpty()) {
			return CompletableFuture.completedFuture(new SearchResult(List.of(), "Type a genre or station name."));
		}
		String enc = URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
		// Search by name first; if few matches, also search by tag
		String byName = "/json/stations/search?name=" + enc + "&codec=MP3&hidebroken=true&limit=14&order=clickcount&reverse=true";
		return queryMirrorsAsync(byName).thenCompose(res -> {
			if (res.hasError() || res.stations().size() >= 4) {
				return CompletableFuture.completedFuture(res);
			}
			String tag = URLEncoder.encode(trimmed.toLowerCase(Locale.ROOT), StandardCharsets.UTF_8);
			String byTag = "/json/stations/search?tag=" + tag + "&codec=MP3&hidebroken=true&limit=14&order=clickcount&reverse=true";
			return queryMirrorsAsync(byTag).thenApply(tagRes -> {
				List<DiscoveredStation> merged = new ArrayList<>(res.stations());
				for (DiscoveredStation st : tagRes.stations()) {
					if (merged.stream().noneMatch(e -> e.streamUrl().equals(st.streamUrl()))) {
						merged.add(st);
					}
				}
				String err = merged.isEmpty() ? (tagRes.hasError() ? tagRes.errorMessage() : "No MP3 stations found.") : "";
				return new SearchResult(merged, err);
			});
		});
	}

	private CompletableFuture<SearchResult> queryMirrorsAsync(String pathAndQuery) {
		return queryMirror(pathAndQuery, 0);
	}

	private CompletableFuture<SearchResult> queryMirror(String path, int index) {
		if (this.closed || index >= this.mirrors.size()) {
			return CompletableFuture.completedFuture(new SearchResult(List.of(), "Directory unavailable."));
		}
		String base = this.mirrors.get(index);
		HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
				.timeout(this.requestTimeout)
				.header("User-Agent", "MineRadio6/1.0 (Minecraft Fabric Mod)")
				.GET()
				.build();
		CompletableFuture<HttpResponse<String>> pending = this.http.sendAsync(request,
				limitedStringBody(2 * 1024 * 1024));
		// Also bound body consumption on JDKs where request.timeout only covers headers.
		return pending.thenApply(response -> {
			if (response.statusCode() != 200) {
				return new SearchResult(List.of(), "Directory returned HTTP " + response.statusCode());
			}
			return new SearchResult(parseStations(response.body()), "");
		}).orTimeout(this.requestTimeout.toMillis(), TimeUnit.MILLISECONDS).exceptionally(error -> {
			pending.cancel(true);
			LOGGER.debug("Radio Browser mirror {} failed", base, error);
			return new SearchResult(List.of(), "Could not load Radio Browser. Try again.");
		}).thenCompose(result -> result.hasError() && index + 1 < this.mirrors.size()
				? queryMirror(path, index + 1)
				: CompletableFuture.completedFuture(result));
	}

	private static List<DiscoveredStation> parseStations(String json) {
		List<DiscoveredStation> out = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		// A broken response should try the next mirror. A broken row must not discard later rows.
		JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
		for (JsonElement el : arr) {
			if (!el.isJsonObject()) {
				continue;
			}
			JsonObject obj = el.getAsJsonObject();
			String hls = getStr(obj, "hls", "");
			if ("1".equals(hls) || "true".equalsIgnoreCase(hls)) {
				continue;
			}
			String url = getStr(obj, "url_resolved", "").trim();
			if (url.isEmpty()) {
				url = getStr(obj, "url", "").trim();
			}
			String name = sanitize(getStr(obj, "name", "Live Station"));
			if (name.isEmpty() || !isHttpUrl(url) || url.toLowerCase(Locale.ROOT).contains(".m3u8") || !seen.add(url)) {
				continue;
			}
			String tags = sanitize(getStr(obj, "tags", ""));
			String firstTag = tags.contains(",") ? tags.substring(0, tags.indexOf(',')).trim() : tags;
			String countryCode = sanitize(getStr(obj, "countrycode", "")).toUpperCase(Locale.ROOT);
			String countryName = sanitize(getStr(obj, "country", ""));
			String favicon = getStr(obj, "favicon", "").trim();
			int bitrate;
			try {
				bitrate = Integer.parseInt(getStr(obj, "bitrate", "128"));
			} catch (NumberFormatException malformed) {
				bitrate = 128;
			}
			out.add(new DiscoveredStation(name, firstTag, countryCode, countryName, bitrate, url, isHttpUrl(favicon) ? favicon : ""));
		}
		return out;
	}

	public static boolean isHttpUrl(String value) {
		if (value == null || value.isEmpty()) {
			return false;
		}
		try {
			URI uri = URI.create(value);
			return uri.getHost() != null && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()));
		} catch (IllegalArgumentException malformed) {
			return false;
		}
	}

	private static String getStr(JsonObject obj, String key, String fallback) {
		JsonElement value = obj.get(key);
		return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
	}

	private static String sanitize(String raw) {
		return WHITESPACE.matcher(raw).replaceAll(" ").trim();
	}

	private static HttpResponse.BodyHandler<String> limitedStringBody(int maxBytes) {
		return info -> HttpResponse.BodySubscribers.mapping(
				new LimitedBytesSubscriber(maxBytes),
				bytes -> new String(bytes, StandardCharsets.UTF_8)
		);
	}

	private static final class LimitedBytesSubscriber implements HttpResponse.BodySubscriber<byte[]> {
		private final int maxBytes;
		private final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		private final CompletableFuture<byte[]> future = new CompletableFuture<>();
		private java.util.concurrent.Flow.Subscription subscription;
		private int total;

		LimitedBytesSubscriber(int maxBytes) {
			this.maxBytes = maxBytes;
		}

		@Override
		public java.util.concurrent.CompletionStage<byte[]> getBody() {
			return this.future;
		}

		@Override
		public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) {
			this.subscription = subscription;
			subscription.request(Long.MAX_VALUE);
		}

		@Override
		public void onNext(List<java.nio.ByteBuffer> items) {
			for (java.nio.ByteBuffer buf : items) {
				int rem = buf.remaining();
				if (this.total + rem > this.maxBytes) {
					if (this.subscription != null) {
						this.subscription.cancel();
					}
					this.future.completeExceptionally(new IOException("Response exceeded " + this.maxBytes + " bytes"));
					return;
				}
				byte[] chunk = new byte[rem];
				buf.get(chunk);
				this.out.write(chunk, 0, rem);
				this.total += rem;
			}
		}

		@Override
		public void onError(Throwable throwable) {
			this.future.completeExceptionally(throwable);
		}

		@Override
		public void onComplete() {
			this.future.complete(this.out.toByteArray());
		}
	}
}
