package com.mineradio6.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mineradio6.MineRadio6Client;
import com.mineradio6.config.MineRadioConfig;
import com.mineradio6.config.RadioStation;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Optional Spotify BYO-Client-ID PKCE OAuth remote controller.
 * Supports playlist browsing, live Now Playing polling,
 * and remote playback controls (play/pause, next, previous, shuffle, volume).
 */
public final class SpotifyProvider {
	public record SpotifyPlaylist(String id, String name, String uri, int trackCount, String imageUrl) {
		public RadioStation toWheelTile() {
			String clean = this.name == null || this.name.isBlank() ? "PLAYLIST" : this.name.trim();
			String[] words = clean.toUpperCase().split("\\s+");
			String top = words.length > 0 ? trimWord(words[0], 7) : "SPOTIFY";
			String bot = words.length > 1 ? trimWord(words[1], 7) : "MIX";
			int hash = Math.abs((clean + this.id).hashCode());
			int[][] palettes = {
					{ 0xFF1DB954, 0xFF0D3B20, 0xFF9BF0B5 },
					{ 0xFF1AA34A, 0xFF102838, 0xFF66F2A8 },
					{ 0xFF22C55E, 0xFF1B1E32, 0xFFBEF264 },
					{ 0xFF10B981, 0xFF0F2E2C, 0xFF5EEAD4 },
					{ 0xFF16A34A, 0xFF271B36, 0xFF86EFAC }
			};
			int[] p = palettes[Math.floorMod(hash, palettes.length)];
			return new RadioStation(
					"sp_" + this.id,
					clean.toUpperCase(),
					"Spotify Playlist",
					top,
					bot,
					this.uri,
					p[0],
					p[1],
					p[2]
			);
		}

		private static String trimWord(String s, int max) {
			return s.length() <= max ? s : s.substring(0, max);
		}
	}

	public record NowPlaying(String title, String artist, boolean playing, String imageUrl) {
		private static final java.util.regex.Pattern SPACING = java.util.regex.Pattern.compile("\\s+");

		public NowPlaying {
			title = SPACING.matcher(title).replaceAll(" ").trim();
			artist = SPACING.matcher(artist).replaceAll(" ").trim();
		}
	}

	public record SpotifyDevice(String id, String name, String type, boolean active, boolean restricted, int volumePercent) {
		public boolean isComputer() {
			return "Computer".equalsIgnoreCase(this.type);
		}

		public String shortLabel() {
			String prefix = isComputer() ? "PC" : ("Smartphone".equalsIgnoreCase(this.type) ? "PHONE" : this.type.toUpperCase());
			return prefix + ": " + this.name;
		}
	}

	public record SpotifyTrack(String id, String title, String artist, String uri, long durationMs, String imageUrl) {
		public String formattedDuration() {
			if (this.durationMs <= 0L) {
				return "";
			}
			long sec = this.durationMs / 1000L;
			return (sec / 60L) + ":" + (sec % 60L < 10 ? "0" : "") + sec % 60L;
		}
	}

	// Only the client tick commits a snapshot. A late HTTP/desktop reply cannot overwrite a newer action.
	public record Playback(NowPlaying track, boolean local, String album, SpotifyDevice device,
			int volume, boolean shuffle, String contextUri) {
		public static final Playback EMPTY = new Playback(null, false, "", null, -1, false, "");
	}

	private static final int CALLBACK_PORT = 28465;
	private static final String REDIRECT_URI = "http://127.0.0.1:" + CALLBACK_PORT + "/callback";
	private static final String SCOPES = "playlist-read-private playlist-read-collaborative user-read-playback-state user-modify-playback-state user-read-currently-playing";

	private final ExecutorService httpExecutor;
	private final HttpClient http;
	private final int callbackPort;
	private final Object tokenLock = new Object();
	private volatile boolean closed;
	private volatile boolean expiredLogin;
	private volatile long rateLimitedUntil;
	private CompletableFuture<Void> volumeTail = CompletableFuture.completedFuture(null);
	private volatile long volumeRevision;

	public SpotifyProvider() {
		this.httpExecutor = Executors.newCachedThreadPool(r -> {
			Thread t = new Thread(r, "MineRadio6-SpotifyHTTP");
			t.setDaemon(true);
			return t;
		});
		this.http = HttpClient.newBuilder()
				.connectTimeout(java.time.Duration.ofSeconds(5))
				.executor(this.httpExecutor)
				.build();
		this.callbackPort = CALLBACK_PORT;
	}

	private static HttpResponse.BodyHandler<String> jsonBody() {
		return limitedStringBody(4 * 1024 * 1024);
	}

	private static HttpRequest.Builder request(String url) {
		return HttpRequest.newBuilder(URI.create(url)).timeout(java.time.Duration.ofSeconds(6));
	}

	private <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler)
			throws IOException, InterruptedException {
		if (this.closed) {
			throw new IOException("Spotify disconnected");
		}
		if (System.currentTimeMillis() < this.rateLimitedUntil) {
			throw new IOException("Spotify rate limit, retry later");
		}
		// Bound the complete response, including a server that sends headers and stalls mid-body.
		var pending = this.http.sendAsync(req, handler);
		HttpResponse<T> result;
		try {
			result = pending.get(req.timeout().orElseThrow().toMillis(), TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			pending.cancel(true);
			throw new HttpTimeoutException("Spotify request timed out");
		} catch (InterruptedException e) {
			pending.cancel(true);
			throw e;
		} catch (ExecutionException e) {
			throw e.getCause() instanceof IOException io ? io : new IOException("Spotify request failed", e.getCause());
		}
		if (this.closed) {
			throw new IOException("Spotify disconnected");
		}
		if (result.statusCode() == 401) {
			this.tokenExpiresAtMs = 0;
		} else if (result.statusCode() == 429) {
			long seconds;
			try {
				seconds = result.headers().firstValueAsLong("Retry-After").orElse(10);
			} catch (NumberFormatException e) {
				seconds = 10;
			}
			this.rateLimitedUntil = System.currentTimeMillis() + Math.max(1, Math.min(3600, seconds)) * 1000;
		}
		return result;
	}

	private void reportError(String action, Exception e) {
		if (e instanceof InterruptedException) {
			Thread.currentThread().interrupt();
		}
		this.statusMessage = action + " failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
	}

	private final LocalMediaProvider localMedia = new LocalMediaProvider();
	private volatile String accessToken = "";
	private volatile long tokenExpiresAtMs = 0L;
	private volatile HttpServer pendingServer;
	private volatile String statusMessage = "Not connected";
	private volatile boolean spotifyPlaying = false;
	private volatile boolean shuffleEnabled = false;
	private volatile boolean premiumRequired = false;
	private volatile Playback current = Playback.EMPTY;
	private record LocalSnapshot(LocalMediaProvider.LocalMediaState source, Playback playback) {}
	private volatile LocalSnapshot localSnapshot;
	private volatile List<SpotifyDevice> availableDevices = List.of();
	private volatile String preferredDeviceId = "";
	private volatile String activeDeviceLabel = "";
	private volatile boolean activeDeviceIsComputer = false;
	private volatile int deviceVolumePercent = -1;
	private volatile long lastLocalVolumeWriteMs = 0L;
	private volatile long lastDeviceFetchMs = 0L;

	public boolean isConnected(MineRadioConfig config) {
		if (this.closed || this.expiredLogin || config == null || config.spotifyClientId == null || config.spotifyClientId.isBlank()) {
			return false;
		}
		return (!this.accessToken.isBlank() && System.currentTimeMillis() < this.tokenExpiresAtMs)
				|| !config.spotifyRefreshToken.isBlank();
	}

	/** A revoked refresh token is terminal. Clear it once on the client thread. */
	public synchronized boolean consumeExpiredLogin(MineRadioConfig config) {
		if (!this.expiredLogin || this.closed) {
			return false;
		}
		config.spotifyRefreshToken = "";
		config.save();
		this.accessToken = "";
		this.tokenExpiresAtMs = 0;
		this.availableDevices = List.of();
		this.preferredDeviceId = "";
		this.activeDeviceLabel = "";
		this.activeDeviceIsComputer = false;
		this.lastDeviceFetchMs = 0;
		this.deviceVolumePercent = -1;
		this.premiumRequired = false;
		this.current = Playback.EMPTY;
		this.localSnapshot = null;
		this.spotifyPlaying = false;
		this.expiredLogin = false;
		return true;
	}

	public boolean isLocalSpotifyDetected() {
		return this.current.local() && this.current.track() != null;
	}

	public boolean isAnySpotifyAvailable(MineRadioConfig config) {
		return isConnected(config) || isLocalSpotifyDetected();
	}

	public boolean isFreeLocalMode(MineRadioConfig config) {
		return !isConnected(config) && isLocalSpotifyDetected();
	}

	public boolean isPremiumRequired() {
		return this.premiumRequired;
	}

	public NowPlaying getLastNowPlaying() {
		return this.current.track();
	}

	public String getLastLocalAlbum() {
		return this.current.album();
	}

	public void acceptPlayback(Playback playback) {
		if (!this.current.equals(playback)) {
			this.current = playback;
		}
		this.spotifyPlaying = playback.track() != null && playback.track().playing();
		this.shuffleEnabled = playback.shuffle();
		updateSyncedVolumeFromSpotify(playback.volume());
		if (playback.local() || playback.device() != null) {
			this.activeDeviceLabel = playback.local() ? (isLocalSpotifyDetected() ? "PC: Spotify" : "") : playback.device().shortLabel();
			if (!playback.local() && !playback.device().restricted() && !playback.device().id().isBlank()) {
				this.preferredDeviceId = playback.device().id();
			}
			this.activeDeviceIsComputer = playback.local() ? isLocalSpotifyDetected() : playback.device().isComputer();
		}
	}

	public synchronized void shutdown() {
		if (this.closed) {
			return;
		}
		this.closed = true;
		stopPendingServer();
		this.localMedia.shutdown();
		if (this.httpExecutor != null) {
			this.httpExecutor.shutdownNow();
		}
	}

	// Each ID has its own provider. Retire it before replacing any credentials.
	public void disconnect() {
		shutdown();
		this.accessToken = "";
		this.current = Playback.EMPTY;
		this.localSnapshot = null;
		this.spotifyPlaying = false;
	}

	public CompletableFuture<Playback> refreshSpotifyAsync(MineRadioConfig config) {
		if (isConnected(config) && !this.premiumRequired) {
			return fetchCurrentlyPlayingAsync(config);
		}
		return this.localMedia.resetAndPollAsync().thenApply(this::localPlayback);
	}

	public boolean isSpotifyPlaying() {
		return this.spotifyPlaying;
	}

	public boolean isShuffleEnabled() {
		return this.shuffleEnabled;
	}

	public String getStatusMessage() {
		return this.statusMessage;
	}

	public String getActiveDeviceLabel() {
		return this.activeDeviceLabel;
	}

	public boolean isActiveDeviceComputer() {
		return this.activeDeviceIsComputer;
	}

	public List<SpotifyDevice> getAvailableDevices() {
		return this.availableDevices;
	}

	public int getDeviceVolumePercent() {
		int volume = this.deviceVolumePercent;
		return volume >= 0 && volume <= 100 ? volume : 65;
	}

	public float getDeviceVolume01() {
		return getDeviceVolumePercent() / 100.0F;
	}

	private void updateSyncedVolumeFromSpotify(int pct) {
		if (pct < 0 || pct > 100) {
			return;
		}
		if (System.currentTimeMillis() - this.lastLocalVolumeWriteMs < 2000L) {
			return;
		}
		this.deviceVolumePercent = pct;
	}

	public synchronized String startPkceLogin(MineRadioConfig config, Runnable onConnected) {
		if (this.closed || config.spotifyClientId == null || config.spotifyClientId.isBlank()) {
			this.statusMessage = "Paste your Spotify Client ID in ⚙ Settings first.";
			return null;
		}
		try {
			stopPendingServer();
			String clientId = config.spotifyClientId.trim();
			String state = generateVerifier();
			String verifier = generateVerifier();
			String challenge = sha256Base64Url(verifier);

			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", this.callbackPort), 0);
			// stop(0) joins the HTTP dispatcher. Keep token work off it so a disconnect
			// cannot wait for its own provider lock or a stalled token exchange.
			server.setExecutor(command -> { Thread t = new Thread(command, "MineRadio6-OAuth"); t.setDaemon(true); t.start(); });
			this.pendingServer = server;
			String redirect = callbackUrl(server);
			var claimed = new java.util.concurrent.atomic.AtomicBoolean();
			server.createContext("/callback", exchange -> {
				String query = exchange.getRequestURI().getRawQuery();
				if (this.pendingServer != server || !"/callback".equals(exchange.getRequestURI().getPath())
						|| !"GET".equals(exchange.getRequestMethod()) || !state.equals(extractQueryParam(query, "state"))
						|| !claimed.compareAndSet(false, true)) {
					exchange.sendResponseHeaders(400, -1);
					exchange.close();
					return;
				}
				try (exchange) {
					String code = extractQueryParam(query, "code");
					String responseHtml;
					if (code != null && !code.isBlank()) {
						boolean ok = exchangeCode(config, clientId, code, verifier, server);
						responseHtml = ok
								? "<html><body style='background:#111;color:#5f8;font-family:sans-serif;text-align:center;padding:48px'><h2>MineRadio 6 Connected to Spotify!</h2><p>You can close this tab and return to Minecraft.</p></body></html>"
								: "<html><body style='background:#111;color:#f66;font-family:sans-serif;text-align:center;padding:48px'><h2>Spotify Login Failed</h2><p>Check your Client ID and Redirect URI: " + redirect + "</p></body></html>";
						if (ok && this.pendingServer == server && onConnected != null) {
							onConnected.run();
						}
					} else {
						this.statusMessage = "Spotify authorization cancelled";
						responseHtml = "<html><body style='background:#111;color:#f66;font-family:sans-serif;text-align:center;padding:48px'><h2>Authorization Cancelled</h2></body></html>";
					}
					byte[] bytes = responseHtml.getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
					exchange.sendResponseHeaders(200, bytes.length);
					try (OutputStream os = exchange.getResponseBody()) {
						os.write(bytes);
					}
				} finally {
					CompletableFuture.runAsync(() -> stopServerIfCurrent(server));
				}
			});
			server.start();
			CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(() -> {
				synchronized (this) {
					if (this.pendingServer == server) {
						this.statusMessage = "Spotify login timed out";
						stopPendingServer();
					}
				}
			});

			String authUrl = "https://accounts.spotify.com/authorize"
					+ "?response_type=code"
					+ "&client_id=" + urlEnc(clientId)
					+ "&state=" + state
					+ "&scope=" + urlEnc(SCOPES)
					+ "&redirect_uri=" + urlEnc(redirect)
					+ "&code_challenge_method=S256"
					+ "&code_challenge=" + urlEnc(challenge);
			this.statusMessage = "Waiting for Spotify login in browser...";
			return authUrl;
		} catch (Exception e) {
			stopPendingServer();
			MineRadio6Client.LOGGER.warn("Failed to start Spotify OAuth callback server: {}", e.getMessage());
			this.statusMessage = "OAuth server error: " + e.getMessage();
			return null;
		}
	}

	public CompletableFuture<List<SpotifyPlaylist>> fetchPlaylistsAsync(MineRadioConfig config) {
		return CompletableFuture.supplyAsync(() -> {
			List<SpotifyPlaylist> playlists = new ArrayList<>();
			if (!ensureAccessToken(config)) {
				return playlists;
			}
			try {
				HttpRequest req = request("https://api.spotify.com/v1/me/playlists?limit=25")
						.header("Authorization", "Bearer " + this.accessToken)
						.GET()
						.build();
				HttpResponse<String> resp = send(req, jsonBody());
				if (resp.statusCode() == 200) {
					JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
					JsonArray items = root.getAsJsonArray("items");
					if (items != null) {
						for (JsonElement el : items) {
							if (!el.isJsonObject()) {
								continue;
							}
							JsonObject obj = el.getAsJsonObject();
							String id = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString() : "";
							String name = obj.has("name") && !obj.get("name").isJsonNull() ? obj.get("name").getAsString() : "Playlist";
							String uri = obj.has("uri") && !obj.get("uri").isJsonNull() ? obj.get("uri").getAsString() : "";
							int tracks = extractTrackCount(obj);
							String imageUrl = extractImageUrl(obj, false);
							if (!uri.isBlank()) {
								playlists.add(new SpotifyPlaylist(id, name, uri, tracks, imageUrl));
							}
						}
					}
					this.statusMessage = playlists.size() + " playlists synced";
				} else {
					this.statusMessage = "Spotify API error: HTTP " + resp.statusCode();
				}
			} catch (Exception e) {
				reportError("Spotify", e);
			}
			return playlists;
		});
	}

	private static int extractTrackCount(JsonObject obj) {
		if (obj.has("tracks") && obj.get("tracks").isJsonObject()) {
			JsonObject t = obj.getAsJsonObject("tracks");
			if (t.has("total") && !t.get("total").isJsonNull()) {
				return t.get("total").getAsInt();
			}
		}
		if (obj.has("items") && obj.get("items").isJsonObject()) {
			JsonObject t = obj.getAsJsonObject("items");
			if (t.has("total") && !t.get("total").isJsonNull()) {
				return t.get("total").getAsInt();
			}
		}
		return -1;
	}

	private static String extractImageUrl(JsonObject obj, boolean preferSmall) {
		if (obj == null || !obj.has("images") || !obj.get("images").isJsonArray()) {
			return "";
		}
		JsonArray images = obj.getAsJsonArray("images");
		if (images.isEmpty()) {
			return "";
		}
		String fallback = "";
		String best = "";
		int bestWidth = preferSmall ? Integer.MAX_VALUE : -1;
		for (JsonElement el : images) {
			if (!el.isJsonObject()) {
				continue;
			}
			JsonObject img = el.getAsJsonObject();
			if (!img.has("url") || img.get("url").isJsonNull()) {
				continue;
			}
			String url = img.get("url").getAsString();
			if (url.isBlank()) {
				continue;
			}
			if (fallback.isBlank()) {
				fallback = url;
			}
			int w = img.has("width") && !img.get("width").isJsonNull() ? img.get("width").getAsInt() : 0;
			if (preferSmall) {
				if (w >= 64 && w < bestWidth) {
					bestWidth = w;
					best = url;
				}
			} else {
				// For wheel tiles, prefer ~300px (sharp & lightweight), else largest available
				if (w >= 160 && w <= 400) {
					return url;
				}
				if (w > bestWidth) {
					bestWidth = w;
					best = url;
				}
			}
		}
		return !best.isBlank() ? best : fallback;
	}

	public CompletableFuture<List<SpotifyTrack>> fetchPlaylistTracksAsync(MineRadioConfig config, String playlistId) {
		return CompletableFuture.supplyAsync(() -> {
			List<SpotifyTrack> out = new ArrayList<>();
			if (playlistId == null || playlistId.isBlank() || !ensureAccessToken(config)) {
				return out;
			}
			String[] endpoints = {
					"https://api.spotify.com/v1/playlists/" + playlistId + "/items?limit=50",
					"https://api.spotify.com/v1/playlists/" + playlistId + "/tracks?limit=50"
			};
			for (String url : endpoints) {
				try {
					HttpRequest req = request(url)
							.header("Authorization", "Bearer " + this.accessToken)
							.GET()
							.build();
					HttpResponse<String> resp = send(req, jsonBody());
					if (resp.statusCode() == 200 && resp.body() != null) {
						JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
						JsonArray items = root.getAsJsonArray("items");
						if (items != null) {
							for (JsonElement el : items) {
								if (!el.isJsonObject()) {
									continue;
								}
								JsonObject entry = el.getAsJsonObject();
								JsonObject trackObj = null;
								if (entry.has("item") && entry.get("item").isJsonObject()) {
									trackObj = entry.getAsJsonObject("item");
								} else if (entry.has("track") && entry.get("track").isJsonObject()) {
									trackObj = entry.getAsJsonObject("track");
								}
								if (trackObj == null) {
									continue;
								}
								String uri = trackObj.has("uri") && !trackObj.get("uri").isJsonNull()
										? trackObj.get("uri").getAsString()
										: "";
								if (uri.isBlank()) {
									continue;
								}
								String id = trackObj.has("id") && !trackObj.get("id").isJsonNull()
										? trackObj.get("id").getAsString()
										: "";
								String title = trackObj.has("name") && !trackObj.get("name").isJsonNull()
										? trackObj.get("name").getAsString()
										: "Unknown Track";
								long dur = trackObj.has("duration_ms") && !trackObj.get("duration_ms").isJsonNull()
										? trackObj.get("duration_ms").getAsLong()
										: 0L;
								StringBuilder artists = new StringBuilder();
								if (trackObj.has("artists") && trackObj.get("artists").isJsonArray()) {
									for (JsonElement a : trackObj.getAsJsonArray("artists")) {
										if (!a.isJsonObject()) {
											continue;
										}
										if (artists.length() > 0) {
											artists.append(", ");
										}
										artists.append(stringValue(a.getAsJsonObject(), "name"));
									}
								}
								String albumImg = "";
								if (trackObj.has("album") && trackObj.get("album").isJsonObject()) {
									albumImg = extractImageUrl(trackObj.getAsJsonObject("album"), true);
								}
								out.add(new SpotifyTrack(id, title, artists.toString(), uri, dur, albumImg));
							}
						}
						this.statusMessage = out.size() + " tracks loaded";
						return out;
					}
					this.statusMessage = "Track load HTTP " + resp.statusCode();
					if (resp.statusCode() != 404 && resp.statusCode() != 400) {
						break;
					}
				} catch (Exception e) {
					reportError("Track load", e);
					break;
				}
			}
			return out;
		});
	}

	public CompletableFuture<List<SpotifyDevice>> fetchDevicesAsync(MineRadioConfig config) {
		return CompletableFuture.supplyAsync(() -> {
			if (!ensureAccessToken(config)) {
				return this.availableDevices;
			}
			if (refreshDevicesSync()) {
				resolveTargetDeviceSync(false);
			}
			return this.availableDevices;
		});
	}

	public CompletableFuture<SpotifyDevice> cycleTargetDeviceAsync(MineRadioConfig config) {
		return CompletableFuture.supplyAsync(() -> {
			if (!ensureAccessToken(config)) {
				return null;
			}
			if (!refreshDevicesSync()) {
				return null;
			}
			List<SpotifyDevice> usable = this.availableDevices.stream()
					.filter(d -> !d.restricted() && !d.id().isBlank())
					.toList();
			if (usable.isEmpty()) {
				this.activeDeviceLabel = "NO SPOTIFY OPEN";
				this.activeDeviceIsComputer = false;
				this.statusMessage = "Open Spotify Desktop on your PC first";
				return null;
			}
			SpotifyDevice current = resolveTargetDeviceSync(false);
			int nextIdx = 0;
			if (current != null) {
				for (int i = 0; i < usable.size(); i++) {
					if (usable.get(i).id().equals(current.id())) {
						nextIdx = (i + 1) % usable.size();
						break;
					}
				}
			}
			SpotifyDevice chosen = usable.get(nextIdx);
			if (!transferPlaybackSync(chosen.id(), this.spotifyPlaying)) {
				return null;
			}
			this.preferredDeviceId = chosen.id();
			this.activeDeviceLabel = chosen.shortLabel();
			this.activeDeviceIsComputer = chosen.isComputer();
			if (chosen.volumePercent() >= 0) {
				updateSyncedVolumeFromSpotify(chosen.volumePercent());
			}
			this.statusMessage = "Spotify output: " + chosen.shortLabel();
			return chosen;
		});
	}

	private final Object devicesLock = new Object();

	private boolean refreshDevicesSync() {
		synchronized (this.devicesLock) {
			return refreshDevicesSyncLocked();
		}
	}

	private boolean refreshDevicesSyncLocked() {
		try {
			HttpRequest req = request("https://api.spotify.com/v1/me/player/devices")
					.header("Authorization", "Bearer " + this.accessToken)
					.GET()
					.build();
			HttpResponse<String> resp = send(req, jsonBody());
			if (resp.statusCode() == 200 && resp.body() != null) {
				JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
				JsonArray arr = root.getAsJsonArray("devices");
				List<SpotifyDevice> list = new ArrayList<>();
				if (arr != null) {
					for (JsonElement el : arr) {
						if (!el.isJsonObject()) {
							continue;
						}
						JsonObject d = el.getAsJsonObject();
						String id = d.has("id") && !d.get("id").isJsonNull() ? d.get("id").getAsString() : "";
						String name = d.has("name") && !d.get("name").isJsonNull() ? d.get("name").getAsString() : "Device";
						String type = d.has("type") && !d.get("type").isJsonNull() ? d.get("type").getAsString() : "Device";
						boolean active = d.has("is_active") && !d.get("is_active").isJsonNull() && d.get("is_active").getAsBoolean();
						boolean restricted = d.has("is_restricted") && !d.get("is_restricted").isJsonNull() && d.get("is_restricted").getAsBoolean();
						int volPct = d.has("volume_percent") && !d.get("volume_percent").isJsonNull() ? d.get("volume_percent").getAsInt() : -1;
						if (!id.isBlank()) {
							list.add(new SpotifyDevice(id, name, type, active, restricted, volPct));
						}
					}
				}
				this.availableDevices = list;
				this.lastDeviceFetchMs = System.currentTimeMillis();
				return true;
			}
			this.statusMessage = "Device list HTTP " + resp.statusCode();
		} catch (Exception e) {
			reportError("Device list", e);
		}
		return false;
	}

	private SpotifyDevice resolveTargetDeviceSync(boolean forceRefresh) {
		if (forceRefresh || System.currentTimeMillis() - this.lastDeviceFetchMs > 12_000L) {
			refreshDevicesSync();
		}
		List<SpotifyDevice> usable = this.availableDevices.stream()
				.filter(d -> !d.restricted() && !d.id().isBlank())
				.toList();
		if (usable.isEmpty()) {
			this.activeDeviceLabel = "NO PC OPEN";
			this.activeDeviceIsComputer = false;
			return null;
		}
		SpotifyDevice chosen = null;
		if (!this.preferredDeviceId.isBlank()) {
			for (SpotifyDevice d : usable) {
				if (d.id().equals(this.preferredDeviceId)) {
					chosen = d;
					break;
				}
			}
		}
		if (chosen == null) {
			chosen = usable.stream().filter(SpotifyDevice::active).findFirst().orElse(null);
		}
		if (chosen == null) {
			String localHost = getLocalHostNameLower();
			List<SpotifyDevice> computers = usable.stream().filter(SpotifyDevice::isComputer).toList();
			if (!computers.isEmpty()) {
				for (SpotifyDevice c : computers) {
					if (!localHost.isBlank() && c.name().toLowerCase().contains(localHost)) {
						chosen = c;
						break;
					}
				}
				if (chosen == null) {
					chosen = computers.stream().filter(SpotifyDevice::active).findFirst().orElse(computers.get(0));
				}
			}
		}
		if (chosen == null) {
			chosen = usable.stream().filter(SpotifyDevice::active).findFirst().orElse(usable.get(0));
		}
		this.activeDeviceLabel = chosen.shortLabel();
		this.activeDeviceIsComputer = chosen.isComputer();
		updateSyncedVolumeFromSpotify(chosen.volumePercent());
		return chosen;
	}

	private boolean transferPlaybackSync(String deviceId, boolean play) {
		if (deviceId == null || deviceId.isBlank()) {
			return false;
		}
		try {
			String body = "{\"device_ids\":[\"" + deviceId + "\"],\"play\":" + play + "}";
			HttpRequest req = request("https://api.spotify.com/v1/me/player")
					.header("Authorization", "Bearer " + this.accessToken)
					.header("Content-Type", "application/json")
					.PUT(HttpRequest.BodyPublishers.ofString(body))
					.build();
			HttpResponse<Void> resp = send(req, HttpResponse.BodyHandlers.discarding());
			if (resp.statusCode() == 204 || resp.statusCode() == 200) {
				return true;
			}
			this.statusMessage = "Device transfer HTTP " + resp.statusCode();
			if (resp.statusCode() == 403) {
				this.premiumRequired = true;
			}
			return false;
		} catch (Exception e) {
			reportError("Device transfer", e);
			return false;
		}
	}

	private static String getLocalHostNameLower() {
		try {
			String host = InetAddress.getLocalHost().getHostName();
			return host != null ? host.trim().toLowerCase() : "";
		} catch (Exception e) {
			return "";
		}
	}

	public CompletableFuture<Boolean> playContextAsync(MineRadioConfig config, String contextUri) {
		return playTrackInContextAsync(config, contextUri, null);
	}

	public CompletableFuture<Boolean> playTrackInContextAsync(MineRadioConfig config, String contextUri, String trackUri) {
		return CompletableFuture.supplyAsync(() -> {
			String uriToOpen = (trackUri != null && !trackUri.isBlank()) ? trackUri : contextUri;
			if (this.closed) {
				return false;
			}
			if (!isConnected(config) || this.premiumRequired) {
				boolean opened = this.localMedia.openSpotifyUri(uriToOpen);
				this.statusMessage = opened
						? "Opened in Spotify Desktop"
						: "Open Spotify Desktop to play";
				return opened;
			}
			if (!ensureAccessToken(config)) {
				return false;
			}
			try {
				SpotifyDevice target = resolveTargetDeviceSync(false);
				String body;
				if (trackUri != null && !trackUri.isBlank() && contextUri != null && !contextUri.isBlank()) {
					body = "{\"context_uri\":\"" + contextUri + "\",\"offset\":{\"uri\":\"" + trackUri + "\"}}";
				} else if (trackUri != null && !trackUri.isBlank()) {
					body = "{\"uris\":[\"" + trackUri + "\"]}";
				} else {
					body = "{\"context_uri\":\"" + contextUri + "\"}";
				}

				String url = "https://api.spotify.com/v1/me/player/play"
						+ (target != null ? "?device_id=" + urlEnc(target.id()) : "");
				HttpRequest req = request(url)
						.header("Authorization", "Bearer " + this.accessToken)
						.header("Content-Type", "application/json")
						.PUT(HttpRequest.BodyPublishers.ofString(body))
						.build();
				HttpResponse<String> resp = send(req, jsonBody());

				// Retry once with freshly fetched devices if cached device went inactive/404
				if (resp.statusCode() == 404) {
					target = resolveTargetDeviceSync(true);
					if (target != null) {
						String retryUrl = "https://api.spotify.com/v1/me/player/play?device_id=" + urlEnc(target.id());
						HttpRequest retryReq = request(retryUrl)
								.header("Authorization", "Bearer " + this.accessToken)
								.header("Content-Type", "application/json")
								.PUT(HttpRequest.BodyPublishers.ofString(body))
								.build();
						resp = send(retryReq, jsonBody());
					}
				}

				if (resp.statusCode() == 204 || resp.statusCode() == 200) {
					this.spotifyPlaying = true;
					if (target != null) {
						this.statusMessage = target.isComputer()
								? "Playing on PC (" + target.name() + ")"
								: "Playing on " + target.name() + " (open Spotify on PC to play here)";
					} else {
						this.statusMessage = "Playing on Spotify";
					}
					return true;
				}
				if (resp.statusCode() == 403) {
					this.premiumRequired = true;
					this.activeDeviceLabel = "PC: Spotify";
					this.activeDeviceIsComputer = true;
					boolean opened = this.localMedia.openSpotifyUri(uriToOpen);
					this.statusMessage = opened
							? "Opened in Spotify Desktop"
							: "Control playback via Spotify Desktop";
					return opened;
				}
				this.statusMessage = resp.statusCode() == 404
						? "Open Spotify Desktop on your PC first"
						: "Spotify playback HTTP " + resp.statusCode();
				return false;
			} catch (Exception e) {
				reportError("Spotify", e);
				return false;
			}
		});
	}

	public CompletableFuture<Boolean> pauseAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.pauseAsync().thenApply(ok -> {
				if (ok) {
					this.spotifyPlaying = false;
				}
				return ok;
			});
		}
		return sendSimpleCommandAsync(config, "PUT", "pause", false, false);
	}

	public CompletableFuture<Boolean> resumeAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.playAsync().thenApply(ok -> {
				if (ok) {
					this.spotifyPlaying = true;
				}
				return ok;
			});
		}
		return sendSimpleCommandAsync(config, "PUT", "play", true, true);
	}

	public CompletableFuture<Boolean> togglePlayPauseAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.togglePlayPauseAsync().thenApply(ok -> {
				if (ok) {
					this.spotifyPlaying = !this.spotifyPlaying;
				}
				return ok;
			});
		}
		return this.spotifyPlaying ? pauseAsync(config) : resumeAsync(config);
	}

	public CompletableFuture<Boolean> nextTrackAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.nextAsync();
		}
		return sendSimpleCommandAsync(config, "POST", "next", true, true);
	}

	public CompletableFuture<Boolean> previousTrackAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.previousAsync();
		}
		return sendSimpleCommandAsync(config, "POST", "previous", true, true);
	}

	public CompletableFuture<Boolean> toggleShuffleAsync(MineRadioConfig config) {
		boolean next = !this.shuffleEnabled;
		return CompletableFuture.supplyAsync(() -> {
			if (!isConnected(config) || this.premiumRequired) {
				this.statusMessage = "Shuffle via API requires Spotify Premium";
				return false;
			}
			if (!ensureAccessToken(config)) {
				return false;
			}
			try {
				SpotifyDevice target = resolveTargetDeviceSync(false);
				String url = "https://api.spotify.com/v1/me/player/shuffle?state=" + next
						+ (target != null ? "&device_id=" + urlEnc(target.id()) : "");
				HttpRequest req = request(url)
						.header("Authorization", "Bearer " + this.accessToken)
						.PUT(HttpRequest.BodyPublishers.noBody())
						.build();
				HttpResponse<Void> resp = send(req, HttpResponse.BodyHandlers.discarding());
				if (resp.statusCode() == 204 || resp.statusCode() == 200) {
					this.shuffleEnabled = next;
					this.statusMessage = "Shuffle: " + (next ? "ON" : "OFF");
					return true;
				}
				if (resp.statusCode() == 403) {
					this.premiumRequired = true;
					this.statusMessage = "Shuffle via API requires Spotify Premium";
				} else {
					this.statusMessage = "Shuffle HTTP " + resp.statusCode();
				}
			} catch (Exception e) {
				reportError("Shuffle", e);
			}
			return false;
		});
	}

	public CompletableFuture<Void> setVolumeAsync(MineRadioConfig config, float volume01) {
		return setVolumePercentAsync(config, Math.max(0, Math.min(100, Math.round(volume01 * 100.0F))));
	}

	public synchronized CompletableFuture<Void> setVolumePercentAsync(MineRadioConfig config, int volumePercent) {
		int pct = Math.max(0, Math.min(100, volumePercent));
		this.deviceVolumePercent = pct;
		this.lastLocalVolumeWriteMs = System.currentTimeMillis();
		long revision = ++this.volumeRevision;
		// Keep one write in flight. Intermediate drag events become no-ops when a newer value arrives.
		this.volumeTail = this.volumeTail.thenComposeAsync(unused -> {
			if (this.closed || revision != this.volumeRevision) {
				return CompletableFuture.completedFuture(false);
			}
			if (!isConnected(config) || this.premiumRequired) {
				return this.localMedia.setVolumePercentAsync(pct);
			}
			if (!ensureAccessToken(config)) {
				return CompletableFuture.completedFuture(false);
			}
			try {
				for (int attempt = 0; attempt < 2; attempt++) {
					SpotifyDevice target = resolveTargetDeviceSync(attempt > 0);
					String url = "https://api.spotify.com/v1/me/player/volume?volume_percent=" + pct
							+ (target != null ? "&device_id=" + urlEnc(target.id()) : "");
					HttpRequest req = request(url).header("Authorization", "Bearer " + this.accessToken)
							.PUT(HttpRequest.BodyPublishers.noBody()).build();
					int code = send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
					if (code == 200 || code == 204) {
						return CompletableFuture.completedFuture(true);
					}
					if (code == 403) {
						this.premiumRequired = true;
						return this.localMedia.setVolumePercentAsync(pct);
					}
					if (code != 404 || attempt > 0) {
						this.statusMessage = "Volume HTTP " + code;
						break;
					}
				}
			} catch (Exception e) {
				reportError("Volume", e);
			}
			return CompletableFuture.completedFuture(false);
		}).handle((ok, err) -> {
			if (revision == this.volumeRevision && !Boolean.TRUE.equals(ok)) {
				this.lastLocalVolumeWriteMs = 0;
				if (err != null || !isConnected(config) || this.premiumRequired) {
					this.statusMessage = "Spotify volume unavailable";
				}
			}
			return null;
		});
		return this.volumeTail;
	}

	private CompletableFuture<Boolean> sendSimpleCommandAsync(
			MineRadioConfig config,
			String method,
			String endpoint,
			boolean setsPlaying,
			boolean targetPreferredDevice
	) {
		return CompletableFuture.supplyAsync(() -> {
			if (!ensureAccessToken(config)) {
				return false;
			}
			try {
				for (int attempt = 0; attempt < 2; attempt++) {
					String url = "https://api.spotify.com/v1/me/player/" + endpoint;
					SpotifyDevice target = targetPreferredDevice ? resolveTargetDeviceSync(attempt > 0) : null;
					if (target != null) {
						url += "?device_id=" + urlEnc(target.id());
					}
					HttpRequest req = request(url)
							.header("Authorization", "Bearer " + this.accessToken)
							.method(method, HttpRequest.BodyPublishers.noBody()).build();
					int code = send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
					if (code == 204 || code == 200) {
						this.spotifyPlaying = setsPlaying;
						return true;
					}
					if (code == 403) {
						this.premiumRequired = true;
						this.statusMessage = "Switched to Spotify Desktop controls";
						return false;
					}
					if (code != 404 || target == null || attempt > 0) {
						this.statusMessage = "Spotify " + endpoint + " HTTP " + code;
						break;
					}
					this.preferredDeviceId = "";
				}
			} catch (Exception e) {
				reportError("Spotify " + endpoint, e);
			}
			return false;
		}).thenCompose(ok -> {
			if (ok || this.closed || !this.premiumRequired) {
				return CompletableFuture.completedFuture(ok);
			}
			return switch (endpoint) {
				case "pause" -> this.localMedia.pauseAsync();
				case "play" -> this.localMedia.playAsync();
				case "next" -> this.localMedia.nextAsync();
				case "previous" -> this.localMedia.previousAsync();
				default -> CompletableFuture.completedFuture(false);
			};
		});
	}

	private CompletableFuture<Playback> pollLocalSpotifyAsync() {
		return this.localMedia.pollAsync().thenApply(this::localPlayback);
	}

	private Playback localPlayback(LocalMediaProvider.LocalMediaState state) {
		LocalSnapshot previous = this.localSnapshot;
		if (previous != null && previous.source() == state) {
			return previous.playback();
		}
		Playback playback = toLocalPlayback(state);
		this.localSnapshot = new LocalSnapshot(state, playback);
		return playback;
	}

	private static Playback toLocalPlayback(LocalMediaProvider.LocalMediaState state) {
		if (state == null || !state.detected()) {
			return new Playback(null, true, "", null, -1, false, "");
		}
		String title = state.title().isBlank() ? "Spotify Desktop" : state.title();
		String artist = state.artist().isBlank() ? (state.playing() ? "Playing" : "Paused") : state.artist();
		return new Playback(new NowPlaying(title, artist, state.playing(), state.artUrl()), true,
				state.album().trim(), null, state.volumePercent(), false, "");
	}

	public CompletableFuture<Playback> fetchCurrentlyPlayingAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return pollLocalSpotifyAsync();
		}
		return CompletableFuture.supplyAsync(() -> {
			try {
				if (!ensureAccessToken(config)) {
					throw new IOException(this.statusMessage);
				}
				HttpRequest req = request("https://api.spotify.com/v1/me/player")
						.header("Authorization", "Bearer " + this.accessToken)
						.GET().build();
				HttpResponse<String> resp = send(req, jsonBody());
				if (resp.statusCode() == 403 || resp.statusCode() == 204) {
					if (resp.statusCode() == 403) {
						this.premiumRequired = true;
						this.statusMessage = "Using Spotify Desktop controls";
					}
					return pollLocalSpotifyAsync();
				}
				if (resp.statusCode() != 200) {
					throw new IOException("HTTP " + resp.statusCode());
				}
				return CompletableFuture.completedFuture(parsePlayback(resp.body()));
			} catch (Exception e) {
				// A transport error is not a pause. Preserve the last confirmed snapshot.
				reportError("Spotify sync", e);
				throw new CompletionException(e);
			}
		}).thenCompose(result -> result);
	}

	private static String stringValue(JsonObject obj, String key) {
		return obj != null && obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString() : "";
	}

	static Playback parsePlayback(String json) {
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		boolean playing = Boolean.parseBoolean(stringValue(root, "is_playing"));
		boolean shuffle = Boolean.parseBoolean(stringValue(root, "shuffle_state"));
		SpotifyDevice device = null;
		int volume = -1;
		if (root.has("device") && root.get("device").isJsonObject()) {
			JsonObject dev = root.getAsJsonObject("device");
			if (dev.has("volume_percent") && dev.get("volume_percent").isJsonPrimitive()) {
				volume = dev.get("volume_percent").getAsInt();
			}
			device = new SpotifyDevice(stringValue(dev, "id"), stringValue(dev, "name"),
					stringValue(dev, "type"), true, Boolean.parseBoolean(stringValue(dev, "is_restricted")), volume);
		}
		NowPlaying track = null;
		if (root.has("item") && root.get("item").isJsonObject()) {
			JsonObject item = root.getAsJsonObject("item");
			String title = stringValue(item, "name");
			StringBuilder artists = new StringBuilder();
			if (item.has("artists") && item.get("artists").isJsonArray()) {
				for (JsonElement entry : item.getAsJsonArray("artists")) {
					String name = entry.isJsonObject() ? stringValue(entry.getAsJsonObject(), "name") : "";
					if (!name.isBlank()) {
						if (!artists.isEmpty()) {
							artists.append(", ");
						}
						artists.append(name);
					}
				}
			}
			String art = item.has("album") && item.get("album").isJsonObject()
					? extractImageUrl(item.getAsJsonObject("album"), true) : extractImageUrl(item, true);
			track = new NowPlaying(title.isBlank() ? "Spotify" : title, artists.toString(), playing, art);
		}
		String context = root.has("context") && root.get("context").isJsonObject()
				? stringValue(root.getAsJsonObject("context"), "uri") : "";
		return new Playback(track, false, "", device, volume, shuffle, context);
	}

	private boolean exchangeCode(MineRadioConfig config, String clientId, String code, String verifier, HttpServer server) {
		try {
			String form = "grant_type=authorization_code"
					+ "&code=" + urlEnc(code)
					+ "&redirect_uri=" + urlEnc(callbackUrl(server))
					+ "&client_id=" + urlEnc(clientId)
					+ "&code_verifier=" + urlEnc(verifier);
			synchronized (this.tokenLock) {
				return handleTokenResponse(config, clientId, form, server);
			}
		} catch (Exception e) {
			reportError("Token exchange", e);
			return false;
		}
	}

	private boolean ensureAccessToken(MineRadioConfig config) {
		synchronized (this.tokenLock) {
			return !this.closed && !this.expiredLogin && refreshTokenIfNeeded(config);
		}
	}

	private boolean refreshTokenIfNeeded(MineRadioConfig config) {
		if (!this.accessToken.isBlank() && System.currentTimeMillis() < this.tokenExpiresAtMs - 30_000L) {
			return true;
		}
		if (config.spotifyClientId.isBlank() || config.spotifyRefreshToken.isBlank()) {
			return false;
		}
		try {
			String form = "grant_type=refresh_token"
					+ "&refresh_token=" + urlEnc(config.spotifyRefreshToken.trim())
					+ "&client_id=" + urlEnc(config.spotifyClientId.trim());
			return handleTokenResponse(config, config.spotifyClientId.trim(), form, null);
		} catch (Exception e) {
			reportError("Spotify authorization", e);
			return false;
		}
	}

	private boolean handleTokenResponse(MineRadioConfig config, String clientId, String formBody, HttpServer server) throws Exception {
		HttpRequest req = request("https://accounts.spotify.com/api/token")
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(formBody))
				.build();
		HttpResponse<String> resp = send(req, jsonBody());
		if (resp.statusCode() != 200) {
			this.statusMessage = "Spotify auth HTTP " + resp.statusCode();
			if (server == null && resp.statusCode() == 400 && resp.body() != null && !resp.body().isBlank()) {
				JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
				if ("invalid_grant".equals(stringValue(json, "error")) && clientId.equals(config.spotifyClientId.trim())) {
					this.expiredLogin = true;
					this.statusMessage = "Spotify login expired. Reconnect in Settings.";
				}
			}
			return false;
		}
		JsonObject obj = JsonParser.parseString(resp.body()).getAsJsonObject();
		String token = stringValue(obj, "access_token");
		long expiresIn = obj.has("expires_in") ? obj.get("expires_in").getAsLong() : 3600L;
		synchronized (this) {
			if (this.closed || !clientId.equals(config.spotifyClientId.trim()) || (server != null && this.pendingServer != server)) {
				return false;
			}
			if (token.isBlank() || expiresIn <= 0) {
				this.statusMessage = "Invalid Spotify authorization response";
				return false;
			}
			this.expiredLogin = false;
			this.accessToken = token;
			this.tokenExpiresAtMs = System.currentTimeMillis() + expiresIn * 1000L;
			String refresh = stringValue(obj, "refresh_token");
			if (!refresh.isBlank() && !refresh.equals(config.spotifyRefreshToken)) {
				config.spotifyRefreshToken = refresh;
				config.save();
			}
			if (server != null) {
				this.premiumRequired = false;
				this.lastDeviceFetchMs = 0;
				this.preferredDeviceId = "";
				this.availableDevices = List.of();
			}
			this.statusMessage = "Connected to Spotify";
			return true;
		}
	}

	private synchronized void stopServerIfCurrent(HttpServer server) {
		if (this.pendingServer == server) {
			stopPendingServer();
		}
	}

	private void stopPendingServer() {
		HttpServer s = this.pendingServer;
		this.pendingServer = null;
		if (s != null) {
			s.stop(0);
		}
	}

	private static String callbackUrl(HttpServer server) {
		return "http://127.0.0.1:" + server.getAddress().getPort() + "/callback";
	}

	private static String generateVerifier() {
		byte[] bytes = new byte[48];
		new SecureRandom().nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static String sha256Base64Url(String input) throws Exception {
		byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
	}

	private static String urlEnc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}

	private static String extractQueryParam(String query, String key) {
		if (query == null) {
			return null;
		}
		for (String part : query.split("&")) {
			String[] kv = part.split("=", 2);
			if (kv.length == 2 && kv[0].equals(key)) {
				return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
			}
		}
		return null;
	}

	public static String redirectUri() {
		return REDIRECT_URI;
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
