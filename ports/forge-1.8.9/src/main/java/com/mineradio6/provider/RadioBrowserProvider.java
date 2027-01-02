package com.mineradio6.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mineradio6.MineRadio6Client;
import com.mineradio6.config.RadioStation;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public final class RadioBrowserProvider {
	public static final class DiscoveredStation {
		private final String name;
		private final String genre;
		private final String countryCode;
		private final String countryName;
		private final int bitrate;
		private final String streamUrl;
		private final String imageUrl;

		public DiscoveredStation(String name, String genre, String countryCode, String countryName, int bitrate, String streamUrl, String imageUrl) {
			this.name = name != null ? name : "Live Station";
			this.genre = genre != null ? genre : "";
			this.countryCode = countryCode != null ? countryCode : "";
			this.countryName = countryName != null ? countryName : "";
			this.bitrate = bitrate;
			this.streamUrl = streamUrl != null ? streamUrl : "";
			this.imageUrl = imageUrl != null ? imageUrl.trim() : "";
		}

		public String name() { return this.name; }
		public String genre() { return this.genre; }
		public String countryCode() { return this.countryCode; }
		public String countryName() { return this.countryName; }
		public int bitrate() { return this.bitrate; }
		public String streamUrl() { return this.streamUrl; }
		public String safeImageUrl() { return this.imageUrl; }

		public RadioStation toRadioStation() {
			String cleanName = this.name.length() > 22 ? this.name.substring(0, 22).trim() : this.name.trim();
			String[] words = cleanName.toUpperCase().split("\\s+");
			String top = words.length > 0 ? trimWord(words[0], 7) : "RADIO";
			String bot = words.length > 1 ? trimWord(words[1], 7) : (this.countryCode.isEmpty() ? "FM" : this.countryCode);
			int hash = Math.abs((cleanName + this.streamUrl).hashCode());
			int[][] palettes = {
					{ 0xFFFF3FA4, 0xFF8E24AA, 0xFFFFE66D },
					{ 0xFF1DB98A, 0xFF0E4D64, 0xFF72F2C8 },
					{ 0xFF2B6CF6, 0xFF4F1D9E, 0xFF66E4FF },
					{ 0xFFE8483C, 0xFF7D1828, 0xFFFFB86C },
					{ 0xFFE7A23C, 0xFF4A3114, 0xFFFFF3C4 },
					{ 0xFF3E4E6E, 0xFF151C2B, 0xFF52E5A8 }
			};
			int[] p = palettes[hash % palettes.length];
			return new RadioStation(
					"rb_" + hash,
					cleanName.toUpperCase(),
					this.genre.isEmpty() ? "Live Internet Radio" : this.genre,
					top, bot, this.streamUrl, p[0], p[1], p[2], this.imageUrl
			);
		}

		private static String trimWord(String s, int max) {
			return s.length() <= max ? s : s.substring(0, max);
		}
	}

	public static final class SearchResult {
		private final List<DiscoveredStation> stations;
		private final String errorMessage;

		public SearchResult(List<DiscoveredStation> stations, String errorMessage) {
			this.stations = stations;
			this.errorMessage = errorMessage != null ? errorMessage : "";
		}

		public List<DiscoveredStation> stations() { return this.stations; }
		public String errorMessage() { return this.errorMessage; }
		public boolean hasError() { return !this.errorMessage.trim().isEmpty(); }
	}

	private static final String[] MIRRORS = {
			"https://de1.api.radio-browser.info",
			"https://fi1.api.radio-browser.info",
			"https://at1.api.radio-browser.info"
	};

	public CompletableFuture<SearchResult> searchByTagAsync(String tag) {
		try {
			String enc = URLEncoder.encode(tag.trim().toLowerCase(), "UTF-8");
			String path = "/json/stations/search?tag=" + enc + "&codec=MP3&hidebroken=true&limit=16&order=clickcount&reverse=true";
			return queryMirrorsAsync(path);
		} catch (Exception e) {
			return CompletableFuture.completedFuture(new SearchResult(Collections.<DiscoveredStation>emptyList(), e.getMessage()));
		}
	}

	public CompletableFuture<SearchResult> searchByQueryAsync(String query) {
		String trimmed = query == null ? "" : query.trim();
		if (trimmed.isEmpty()) {
			return CompletableFuture.completedFuture(new SearchResult(Collections.<DiscoveredStation>emptyList(), "Type a genre or station name."));
		}
		try {
			final String enc = URLEncoder.encode(trimmed, "UTF-8");
			String byName = "/json/stations/search?name=" + enc + "&codec=MP3&hidebroken=true&limit=14&order=clickcount&reverse=true";
			return queryMirrorsAsync(byName).thenCompose(res -> {
				if (res.stations().size() >= 4) {
					return CompletableFuture.completedFuture(res);
				}
				String byTag = "/json/stations/search?tag=" + enc.toLowerCase() + "&codec=MP3&hidebroken=true&limit=14&order=clickcount&reverse=true";
				return queryMirrorsAsync(byTag).thenApply(tagRes -> {
					List<DiscoveredStation> merged = new ArrayList<DiscoveredStation>(res.stations());
					for (DiscoveredStation st : tagRes.stations()) {
						boolean dup = false;
						for (DiscoveredStation existing : merged) {
							if (existing.streamUrl().equals(st.streamUrl())) {
								dup = true;
								break;
							}
						}
						if (!dup) {
							merged.add(st);
						}
					}
					String err = merged.isEmpty() ? (tagRes.hasError() ? tagRes.errorMessage() : "No MP3 stations found.") : "";
					return new SearchResult(merged, err);
				});
			});
		} catch (Exception e) {
			return CompletableFuture.completedFuture(new SearchResult(Collections.<DiscoveredStation>emptyList(), e.getMessage()));
		}
	}

	private CompletableFuture<SearchResult> queryMirrorsAsync(final String pathAndQuery) {
		return CompletableFuture.supplyAsync(() -> {
			String lastErr = "Could not reach Radio Browser directory.";
			for (String base : MIRRORS) {
				try {
					HttpUtil.Response resp = HttpUtil.request("GET", base + pathAndQuery, null, null, 7000);
					if (resp.statusCode == 200 && !resp.body.isEmpty()) {
						return new SearchResult(parseStations(resp.body), "");
					}
					lastErr = "Directory returned HTTP " + resp.statusCode;
				} catch (Exception e) {
					lastErr = "Connection error: " + sanitize(e.getMessage());
					MineRadio6Client.LOGGER.debug("RadioBrowser mirror {} failed: {}", base, lastErr);
				}
			}
			return new SearchResult(Collections.<DiscoveredStation>emptyList(), lastErr);
		});
	}

	private static List<DiscoveredStation> parseStations(String json) {
		List<DiscoveredStation> out = new ArrayList<DiscoveredStation>();
		try {
			JsonArray arr = new JsonParser().parse(json).getAsJsonArray();
			for (JsonElement el : arr) {
				if (!el.isJsonObject()) {
					continue;
				}
				JsonObject obj = el.getAsJsonObject();
				int hls = obj.has("hls") && !obj.get("hls").isJsonNull() ? obj.get("hls").getAsInt() : 0;
				if (hls == 1) {
					continue;
				}
				String url = getStr(obj, "url_resolved", getStr(obj, "url", "")).trim();
				if (url.isEmpty() || !url.startsWith("http") || url.toLowerCase().contains(".m3u8")) {
					continue;
				}
				String name = sanitize(getStr(obj, "name", "Live Station"));
				if (name.isEmpty()) {
					continue;
				}
				String tags = sanitize(getStr(obj, "tags", ""));
				String firstTag = tags.contains(",") ? tags.substring(0, tags.indexOf(',')).trim() : tags;
				String countryCode = sanitize(getStr(obj, "countrycode", ""));
				String countryName = sanitize(getStr(obj, "country", ""));
				String favicon = getStr(obj, "favicon", "").trim();
				if (!favicon.startsWith("http://") && !favicon.startsWith("https://")) {
					favicon = "";
				}
				int bitrate = obj.has("bitrate") && !obj.get("bitrate").isJsonNull() ? obj.get("bitrate").getAsInt() : 128;

				boolean dup = false;
				for (DiscoveredStation s : out) {
					if (s.streamUrl().equals(url)) {
						dup = true;
						break;
					}
				}
				if (!dup) {
					out.add(new DiscoveredStation(name, firstTag, countryCode, countryName, bitrate, url, favicon));
				}
			}
		} catch (Exception ignored) {
		}
		return out;
	}

	private static String getStr(JsonObject obj, String key, String fallback) {
		if (obj.has(key) && !obj.get(key).isJsonNull()) {
			return obj.get(key).getAsString();
		}
		return fallback;
	}

	private static String sanitize(String raw) {
		if (raw == null) {
			return "";
		}
		return raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').replaceAll("\\s+", " ").trim();
	}
}
