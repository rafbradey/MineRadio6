package com.mineradio6.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mineradio6.MineRadio6Client;
import com.mineradio6.config.MineRadioConfig;
import com.mineradio6.config.RadioStation;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Spotify integration for MC 1.8.9 (Java 8):
 * - Local Spotify Desktop bridge via LocalMediaProvider
 * - Optional PKCE OAuth Web API remote controller for browsing playlists & tracks
 */
public final class SpotifyProvider {
	public static final class SpotifyPlaylist {
		private final String id;
		private final String name;
		private final String uri;
		private final int trackCount;
		private final String imageUrl;

		public SpotifyPlaylist(String id, String name, String uri, int trackCount, String imageUrl) {
			this.id = id != null ? id : "";
			this.name = name != null ? name : "Playlist";
			this.uri = uri != null ? uri : "";
			this.trackCount = trackCount;
			this.imageUrl = imageUrl != null ? imageUrl : "";
		}

		public String id() { return this.id; }
		public String name() { return this.name; }
		public String uri() { return this.uri; }
		public int trackCount() { return this.trackCount; }
		public String imageUrl() { return this.imageUrl; }

		public RadioStation toWheelTile() {
			String clean = isBlank(this.name) ? "PLAYLIST" : this.name.trim();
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
			int[] p = palettes[hash % palettes.length];
			return new RadioStation("sp_" + this.id, clean.toUpperCase(), "Spotify Playlist", top, bot, this.uri, p[0], p[1], p[2], this.imageUrl);
		}

		private static String trimWord(String s, int max) {
			return s.length() <= max ? s : s.substring(0, max);
		}
	}

	public static final class NowPlaying {
		private final String title;
		private final String artist;
		private final boolean playing;
		private final String imageUrl;

		public NowPlaying(String title, String artist, boolean playing, String imageUrl) {
			this.title = title != null ? title : "";
			this.artist = artist != null ? artist : "";
			this.playing = playing;
			this.imageUrl = imageUrl != null ? imageUrl : "";
		}

		public String title() { return this.title; }
		public String artist() { return this.artist; }
		public boolean playing() { return this.playing; }
		public String imageUrl() { return this.imageUrl; }
	}

	public static final class SpotifyDevice {
		private final String id;
		private final String name;
		private final String type;
		private final boolean active;
		private final boolean restricted;
		private final int volumePercent;

		public SpotifyDevice(String id, String name, String type, boolean active, boolean restricted, int volumePercent) {
			this.id = id != null ? id : "";
			this.name = name != null ? name : "Device";
			this.type = type != null ? type : "Device";
			this.active = active;
			this.restricted = restricted;
			this.volumePercent = volumePercent;
		}

		public String id() { return this.id; }
		public String name() { return this.name; }
		public String type() { return this.type; }
		public boolean active() { return this.active; }
		public boolean restricted() { return this.restricted; }
		public int volumePercent() { return this.volumePercent; }

		public boolean isComputer() {
			return "Computer".equalsIgnoreCase(this.type);
		}

		public String shortLabel() {
			String prefix = isComputer() ? "PC" : ("Smartphone".equalsIgnoreCase(this.type) ? "PHONE" : this.type.toUpperCase());
			return prefix + ": " + this.name;
		}
	}

	public static final class SpotifyTrack {
		private final String id;
		private final String title;
		private final String artist;
		private final String uri;
		private final long durationMs;
		private final String imageUrl;

		public SpotifyTrack(String id, String title, String artist, String uri, long durationMs, String imageUrl) {
			this.id = id != null ? id : "";
			this.title = title != null ? title : "Unknown Track";
			this.artist = artist != null ? artist : "";
			this.uri = uri != null ? uri : "";
			this.durationMs = durationMs;
			this.imageUrl = imageUrl != null ? imageUrl : "";
		}

		public String id() { return this.id; }
		public String title() { return this.title; }
		public String artist() { return this.artist; }
		public String uri() { return this.uri; }
		public long durationMs() { return this.durationMs; }
		public String imageUrl() { return this.imageUrl; }

		public String formattedDuration() {
			if (this.durationMs <= 0L) {
				return "";
			}
			long sec = this.durationMs / 1000L;
			return (sec / 60L) + ":" + String.format("%02d", sec % 60L);
		}
	}

	private static final int CALLBACK_PORT = 28465;
	private static final String REDIRECT_URI = "http://127.0.0.1:" + CALLBACK_PORT + "/callback";
	public static String redirectUri() { return REDIRECT_URI; }
	private static final String SCOPES = "playlist-read-private playlist-read-collaborative user-read-playback-state user-modify-playback-state user-read-currently-playing";

	private final LocalMediaProvider localMedia = new LocalMediaProvider();
	private volatile String accessToken = "";
	private volatile long tokenExpiresAtMs = 0L;
	private volatile HttpServer pendingServer;
	private volatile String statusMessage = "Not connected";
	private volatile boolean spotifyPlaying = false;
	private volatile boolean shuffleEnabled = false;
	private volatile boolean premiumRequired = false;
	private volatile NowPlaying lastLocalNowPlaying = null;
	private volatile String lastLocalAlbum = "";
	private volatile List<SpotifyDevice> availableDevices = Collections.emptyList();
	private volatile String preferredDeviceId = "";
	private volatile String activeDeviceLabel = "";
	private volatile boolean activeDeviceIsComputer = false;
	private volatile int deviceVolumePercent = -1;
	private volatile long lastLocalVolumeWriteMs = 0L;
	private volatile long lastDeviceFetchMs = 0L;

	public boolean isConnected(MineRadioConfig config) {
		if (config == null || isBlank(config.spotifyClientId)) {
			return false;
		}
		return (!isBlank(this.accessToken) && System.currentTimeMillis() < this.tokenExpiresAtMs)
				|| !isBlank(config.spotifyRefreshToken);
	}

	public boolean isLocalSpotifyDetected() { return this.localMedia.isDetected(); }
	public boolean isAnySpotifyAvailable(MineRadioConfig config) { return isConnected(config) || isLocalSpotifyDetected(); }
	public boolean isPremiumRequired() { return this.premiumRequired; }
	public NowPlaying getLastLocalNowPlaying() { return this.lastLocalNowPlaying; }
	public String getLastLocalAlbum() { return this.lastLocalAlbum; }

	public void shutdown() {
		stopPendingServer();
		this.localMedia.shutdown();
	}

	public void disconnect() {
		stopPendingServer();
		this.accessToken = "";
		this.tokenExpiresAtMs = 0L;
		this.spotifyPlaying = false;
		this.shuffleEnabled = false;
		this.premiumRequired = false;
		this.lastLocalNowPlaying = null;
		this.lastLocalAlbum = "";
		this.availableDevices = Collections.emptyList();
		this.preferredDeviceId = "";
		this.activeDeviceLabel = "";
		this.activeDeviceIsComputer = false;
		this.deviceVolumePercent = -1;
		this.lastDeviceFetchMs = 0L;
		this.statusMessage = "Switched to Spotify Free mode";
	}

	public CompletableFuture<NowPlaying> refreshSpotifyAsync(MineRadioConfig config) {
		if (isConnected(config)) {
			if (this.premiumRequired) {
				this.localMedia.resetAndPollAsync();
			}
			return fetchCurrentlyPlayingAsync(config);
		}
		return this.localMedia.resetAndPollAsync().thenApply(this::applyLocalMediaState);
	}

	public boolean isSpotifyPlaying() { return this.spotifyPlaying; }
	public boolean isShuffleEnabled() { return this.shuffleEnabled; }
	public String getStatusMessage() { return this.statusMessage; }
	public String getActiveDeviceLabel() { return this.activeDeviceLabel; }
	public boolean isActiveDeviceComputer() { return this.activeDeviceIsComputer; }
	public int getDeviceVolumePercent() { return this.deviceVolumePercent >= 0 ? this.deviceVolumePercent : 65; }
	public float getDeviceVolume01() { return getDeviceVolumePercent() / 100.0F; }

	private void updateSyncedVolumeFromSpotify(int pct) {
		if (pct < 0 || pct > 100) {
			return;
		}
		if (System.currentTimeMillis() - this.lastLocalVolumeWriteMs < 2000L) {
			return;
		}
		this.deviceVolumePercent = pct;
	}

	private Map<String, String> authHeaders(boolean json) {
		Map<String, String> h = new HashMap<String, String>();
		h.put("Authorization", "Bearer " + this.accessToken);
		if (json) {
			h.put("Content-Type", "application/json");
		}
		return h;
	}

	public String startPkceLogin(final MineRadioConfig config, final Runnable onConnected) {
		if (isBlank(config.spotifyClientId)) {
			this.statusMessage = "Paste your Spotify Client ID in Settings first.";
			return null;
		}
		try {
			stopPendingServer();
			final String verifier = generateVerifier();
			String challenge = sha256Base64Url(verifier);

			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", CALLBACK_PORT), 0);
			this.pendingServer = server;
			server.createContext("/callback", new HttpHandler() {
				@Override
				public void handle(HttpExchange exchange) throws IOException {
					String query = exchange.getRequestURI().getRawQuery();
					String code = extractQueryParam(query, "code");
					String responseHtml;
					if (!isBlank(code)) {
						boolean ok = exchangeCode(config, code, verifier);
						responseHtml = ok
								? "<html><body style='background:#111;color:#5f8;font-family:sans-serif;text-align:center;padding:48px'><h2>MineRadio 6 Connected to Spotify!</h2><p>You can close this tab and return to Minecraft.</p></body></html>"
								: "<html><body style='background:#111;color:#f66;font-family:sans-serif;text-align:center;padding:48px'><h2>Spotify Login Failed</h2><p>Check your Client ID and Redirect URI: " + REDIRECT_URI + "</p></body></html>";
						if (ok && onConnected != null) {
							onConnected.run();
						}
					} else {
						responseHtml = "<html><body style='background:#111;color:#f66;font-family:sans-serif;text-align:center;padding:48px'><h2>Authorization Cancelled</h2></body></html>";
					}
					byte[] bytes = responseHtml.getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
					exchange.sendResponseHeaders(200, bytes.length);
					try (OutputStream os = exchange.getResponseBody()) {
						os.write(bytes);
					}
					CompletableFuture.runAsync(() -> {
						try {
							Thread.sleep(500);
						} catch (InterruptedException ignored) {
						}
						stopPendingServer();
					});
				}
			});
			server.start();

			String authUrl = "https://accounts.spotify.com/authorize"
					+ "?response_type=code"
					+ "&client_id=" + urlEnc(config.spotifyClientId.trim())
					+ "&scope=" + urlEnc(SCOPES)
					+ "&redirect_uri=" + urlEnc(REDIRECT_URI)
					+ "&code_challenge_method=S256"
					+ "&code_challenge=" + urlEnc(challenge);
			this.statusMessage = "Waiting for Spotify login in browser...";
			return authUrl;
		} catch (Exception e) {
			MineRadio6Client.LOGGER.warn("Failed to start Spotify OAuth callback server: {}", e.getMessage());
			this.statusMessage = "OAuth server error: " + e.getMessage();
			return null;
		}
	}

	public CompletableFuture<List<SpotifyPlaylist>> fetchPlaylistsAsync(final MineRadioConfig config) {
		return CompletableFuture.supplyAsync(() -> {
			List<SpotifyPlaylist> playlists = new ArrayList<SpotifyPlaylist>();
			if (!ensureAccessToken(config)) {
				return playlists;
			}
			try {
				HttpUtil.Response resp = HttpUtil.request("GET", "https://api.spotify.com/v1/me/playlists?limit=25", authHeaders(false), null, 8000);
				if (resp.statusCode == 200) {
					JsonObject root = new JsonParser().parse(resp.body).getAsJsonObject();
					JsonArray items = root.getAsJsonArray("items");
					if (items != null) {
						for (JsonElement el : items) {
							if (!el.isJsonObject()) {
								continue;
							}
							JsonObject obj = el.getAsJsonObject();
							String id = getStr(obj, "id");
							String name = getStr(obj, "name");
							if (isBlank(name)) {
								name = "Playlist";
							}
							String uri = getStr(obj, "uri");
							int tracks = extractTrackCount(obj);
							String imageUrl = extractImageUrl(obj, false);
							if (!isBlank(uri)) {
								playlists.add(new SpotifyPlaylist(id, name, uri, tracks, imageUrl));
							}
						}
					}
					this.statusMessage = playlists.size() + " playlists synced";
				} else {
					this.statusMessage = "Spotify API error: HTTP " + resp.statusCode;
				}
			} catch (Exception e) {
				this.statusMessage = "Spotify error: " + e.getMessage();
			}
			return playlists;
		});
	}

	public CompletableFuture<List<SpotifyTrack>> fetchPlaylistTracksAsync(final MineRadioConfig config, final String playlistId) {
		return CompletableFuture.supplyAsync(() -> {
			List<SpotifyTrack> out = new ArrayList<SpotifyTrack>();
			if (isBlank(playlistId) || !ensureAccessToken(config)) {
				return out;
			}
			String[] endpoints = {
					"https://api.spotify.com/v1/playlists/" + playlistId + "/items?limit=50",
					"https://api.spotify.com/v1/playlists/" + playlistId + "/tracks?limit=50"
			};
			for (String url : endpoints) {
				try {
					HttpUtil.Response resp = HttpUtil.request("GET", url, authHeaders(false), null, 8000);
					if (resp.statusCode == 200 && !isBlank(resp.body)) {
						JsonObject root = new JsonParser().parse(resp.body).getAsJsonObject();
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
								String uri = getStr(trackObj, "uri");
								if (isBlank(uri)) {
									continue;
								}
								String id = getStr(trackObj, "id");
								String title = getStr(trackObj, "name");
								if (isBlank(title)) {
									title = "Unknown Track";
								}
								long dur = trackObj.has("duration_ms") && !trackObj.get("duration_ms").isJsonNull()
										? trackObj.get("duration_ms").getAsLong() : 0L;
								StringBuilder artists = new StringBuilder();
								if (trackObj.has("artists") && trackObj.get("artists").isJsonArray()) {
									for (JsonElement a : trackObj.getAsJsonArray("artists")) {
										if (!a.isJsonObject()) {
											continue;
										}
										if (artists.length() > 0) {
											artists.append(", ");
										}
										artists.append(getStr(a.getAsJsonObject(), "name"));
									}
								}
								String albumImg = "";
								if (trackObj.has("album") && trackObj.get("album").isJsonObject()) {
									albumImg = extractImageUrl(trackObj.getAsJsonObject("album"), true);
								}
								out.add(new SpotifyTrack(id, title, artists.toString(), uri, dur, albumImg));
							}
						}
						if (!out.isEmpty()) {
							this.statusMessage = out.size() + " tracks loaded";
							return out;
						}
					}
				} catch (Exception e) {
					this.statusMessage = "Track load error: " + e.getMessage();
				}
			}
			return out;
		});
	}

	public CompletableFuture<List<SpotifyDevice>> fetchDevicesAsync(final MineRadioConfig config) {
		return CompletableFuture.supplyAsync(() -> {
			if (!ensureAccessToken(config)) {
				return this.availableDevices;
			}
			refreshDevicesSync();
			resolveTargetDeviceSync(false);
			return this.availableDevices;
		});
	}

	public CompletableFuture<SpotifyDevice> cycleTargetDeviceAsync(final MineRadioConfig config) {
		return CompletableFuture.supplyAsync(() -> {
			if (!ensureAccessToken(config)) {
				return null;
			}
			refreshDevicesSync();
			List<SpotifyDevice> usable = getUsableDevices();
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
			this.preferredDeviceId = chosen.id();
			this.activeDeviceLabel = chosen.shortLabel();
			this.activeDeviceIsComputer = chosen.isComputer();
			if (chosen.volumePercent() >= 0) {
				this.deviceVolumePercent = chosen.volumePercent();
			}
			transferPlaybackSync(chosen.id(), this.spotifyPlaying);
			this.statusMessage = "Spotify output: " + chosen.shortLabel();
			return chosen;
		});
	}

	private List<SpotifyDevice> getUsableDevices() {
		List<SpotifyDevice> out = new ArrayList<SpotifyDevice>();
		for (SpotifyDevice d : this.availableDevices) {
			if (!d.restricted() && !isBlank(d.id())) {
				out.add(d);
			}
		}
		return out;
	}

	private void refreshDevicesSync() {
		try {
			HttpUtil.Response resp = HttpUtil.request("GET", "https://api.spotify.com/v1/me/player/devices", authHeaders(false), null, 6000);
			if (resp.statusCode == 200 && !isBlank(resp.body)) {
				JsonObject root = new JsonParser().parse(resp.body).getAsJsonObject();
				JsonArray arr = root.getAsJsonArray("devices");
				List<SpotifyDevice> list = new ArrayList<SpotifyDevice>();
				if (arr != null) {
					for (JsonElement el : arr) {
						if (!el.isJsonObject()) {
							continue;
						}
						JsonObject d = el.getAsJsonObject();
						String id = getStr(d, "id");
						String name = getStr(d, "name");
						String type = getStr(d, "type");
						boolean active = d.has("is_active") && !d.get("is_active").isJsonNull() && d.get("is_active").getAsBoolean();
						boolean restricted = d.has("is_restricted") && !d.get("is_restricted").isJsonNull() && d.get("is_restricted").getAsBoolean();
						int volPct = d.has("volume_percent") && !d.get("volume_percent").isJsonNull() ? d.get("volume_percent").getAsInt() : -1;
						if (!isBlank(id)) {
							list.add(new SpotifyDevice(id, isBlank(name) ? "Device" : name, isBlank(type) ? "Device" : type, active, restricted, volPct));
						}
					}
				}
				this.availableDevices = list;
				this.lastDeviceFetchMs = System.currentTimeMillis();
			}
		} catch (Exception ignored) {
		}
	}

	private SpotifyDevice resolveTargetDeviceSync(boolean forceRefresh) {
		if (forceRefresh || this.availableDevices.isEmpty() || System.currentTimeMillis() - this.lastDeviceFetchMs > 12000L) {
			refreshDevicesSync();
		}
		List<SpotifyDevice> usable = getUsableDevices();
		if (usable.isEmpty()) {
			this.activeDeviceLabel = "NO PC OPEN";
			this.activeDeviceIsComputer = false;
			return null;
		}
		SpotifyDevice chosen = null;
		if (!isBlank(this.preferredDeviceId)) {
			for (SpotifyDevice d : usable) {
				if (d.id().equals(this.preferredDeviceId)) {
					chosen = d;
					break;
				}
			}
		}
		if (chosen == null) {
			String localHost = getLocalHostNameLower();
			List<SpotifyDevice> computers = new ArrayList<SpotifyDevice>();
			for (SpotifyDevice d : usable) {
				if (d.isComputer()) {
					computers.add(d);
				}
			}
			if (!computers.isEmpty()) {
				for (SpotifyDevice c : computers) {
					if (!isBlank(localHost) && c.name().toLowerCase().contains(localHost)) {
						chosen = c;
						break;
					}
				}
				if (chosen == null) {
					for (SpotifyDevice c : computers) {
						if (c.active()) {
							chosen = c;
							break;
						}
					}
					if (chosen == null) {
						chosen = computers.get(0);
					}
				}
			}
		}
		if (chosen == null) {
			for (SpotifyDevice d : usable) {
				if (d.active()) {
					chosen = d;
					break;
				}
			}
			if (chosen == null) {
				chosen = usable.get(0);
			}
		}
		this.activeDeviceLabel = chosen.shortLabel();
		this.activeDeviceIsComputer = chosen.isComputer();
		updateSyncedVolumeFromSpotify(chosen.volumePercent());
		return chosen;
	}

	private boolean transferPlaybackSync(String deviceId, boolean play) {
		if (isBlank(deviceId)) {
			return false;
		}
		try {
			String body = "{\"device_ids\":[\"" + deviceId + "\"],\"play\":" + play + "}";
			HttpUtil.Response resp = HttpUtil.request("PUT", "https://api.spotify.com/v1/me/player", authHeaders(true), body, 6000);
			return resp.statusCode == 204 || resp.statusCode == 200;
		} catch (Exception ignored) {
			return false;
		}
	}

	public CompletableFuture<Boolean> playContextAsync(MineRadioConfig config, String contextUri) {
		return playTrackInContextAsync(config, contextUri, null);
	}

	public CompletableFuture<Boolean> playTrackInContextAsync(final MineRadioConfig config, final String contextUri, final String trackUri) {
		return CompletableFuture.supplyAsync(() -> {
			String uriToOpen = !isBlank(trackUri) ? trackUri : contextUri;
			if (!isConnected(config) || this.premiumRequired) {
				boolean opened = this.localMedia.openSpotifyUri(uriToOpen);
				this.statusMessage = opened ? "Opened in Spotify Desktop" : "Open Spotify Desktop to play";
				return opened;
			}
			if (!ensureAccessToken(config)) {
				return false;
			}
			try {
				SpotifyDevice target = resolveTargetDeviceSync(false);
				String body;
				if (!isBlank(trackUri) && !isBlank(contextUri)) {
					body = "{\"context_uri\":\"" + contextUri + "\",\"offset\":{\"uri\":\"" + trackUri + "\"}}";
				} else if (!isBlank(trackUri)) {
					body = "{\"uris\":[\"" + trackUri + "\"]}";
				} else {
					body = "{\"context_uri\":\"" + contextUri + "\"}";
				}
				String url = "https://api.spotify.com/v1/me/player/play"
						+ (target != null ? "?device_id=" + urlEnc(target.id()) : "");
				HttpUtil.Response resp = HttpUtil.request("PUT", url, authHeaders(true), body, 8000);
				if (resp.statusCode == 404) {
					target = resolveTargetDeviceSync(true);
					if (target != null) {
						resp = HttpUtil.request("PUT",
								"https://api.spotify.com/v1/me/player/play?device_id=" + urlEnc(target.id()),
								authHeaders(true), body, 8000);
					}
				}
				if (resp.statusCode == 204 || resp.statusCode == 200) {
					this.spotifyPlaying = true;
					this.statusMessage = target != null && target.isComputer()
							? "Playing on PC (" + target.name() + ")"
							: "Playing on Spotify";
					return true;
				}
				if (resp.statusCode == 403) {
					this.premiumRequired = true;
					this.activeDeviceLabel = "PC: Spotify";
					this.activeDeviceIsComputer = true;
					boolean opened = this.localMedia.openSpotifyUri(uriToOpen);
					this.statusMessage = opened ? "Opened in Spotify Desktop" : "Control playback via Spotify Desktop";
					return opened;
				}
				this.statusMessage = resp.statusCode == 404
						? "Open Spotify Desktop on your PC first"
						: "Spotify playback HTTP " + resp.statusCode;
				return false;
			} catch (Exception e) {
				this.statusMessage = "Spotify error: " + e.getMessage();
				return false;
			}
		});
	}

	public CompletableFuture<Boolean> pauseAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.pauseAsync().thenApply(ok -> {
				if (ok) { this.spotifyPlaying = false; }
				return ok;
			});
		}
		return sendSimpleCommandAsync(config, "PUT", "pause", false, false);
	}

	public CompletableFuture<Boolean> resumeAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.playAsync().thenApply(ok -> {
				if (ok) { this.spotifyPlaying = true; }
				return ok;
			});
		}
		return sendSimpleCommandAsync(config, "PUT", "play", true, true);
	}

	public CompletableFuture<Boolean> togglePlayPauseAsync(MineRadioConfig config) {
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.togglePlayPauseAsync().thenApply(ok -> {
				if (ok) { this.spotifyPlaying = !this.spotifyPlaying; }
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

	public CompletableFuture<Boolean> toggleShuffleAsync(final MineRadioConfig config) {
		final boolean next = !this.shuffleEnabled;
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
				HttpUtil.Response resp = HttpUtil.request("PUT", url, authHeaders(false), "", 6000);
				if (resp.statusCode == 204 || resp.statusCode == 200) {
					this.shuffleEnabled = next;
					this.statusMessage = "Shuffle: " + (next ? "ON" : "OFF");
					return true;
				}
				if (resp.statusCode == 403) {
					this.premiumRequired = true;
					this.statusMessage = "Shuffle via API requires Spotify Premium";
				}
			} catch (Exception ignored) {
			}
			return false;
		});
	}

	public CompletableFuture<Void> setVolumePercentAsync(final MineRadioConfig config, int volumePercent) {
		final int pct = Math.max(0, Math.min(100, volumePercent));
		this.deviceVolumePercent = pct;
		this.lastLocalVolumeWriteMs = System.currentTimeMillis();
		if (!isConnected(config) || this.premiumRequired) {
			return this.localMedia.setVolumePercentAsync(pct).thenAccept(ok -> {});
		}
		return CompletableFuture.runAsync(() -> {
			if (!ensureAccessToken(config)) {
				return;
			}
			try {
				SpotifyDevice target = resolveTargetDeviceSync(false);
				String url = "https://api.spotify.com/v1/me/player/volume?volume_percent=" + pct
						+ (target != null ? "&device_id=" + urlEnc(target.id()) : "");
				HttpUtil.Response resp = HttpUtil.request("PUT", url, authHeaders(false), "", 6000);
				if (resp.statusCode == 403) {
					this.premiumRequired = true;
					this.activeDeviceLabel = "PC: Spotify";
					this.activeDeviceIsComputer = true;
					this.localMedia.setVolumePercentAsync(pct).join();
					return;
				}
				if (resp.statusCode == 404) {
					target = resolveTargetDeviceSync(true);
					if (target != null) {
						HttpUtil.request("PUT",
								"https://api.spotify.com/v1/me/player/volume?volume_percent=" + pct + "&device_id=" + urlEnc(target.id()),
								authHeaders(false), "", 6000);
					}
				}
			} catch (Exception ignored) {
			}
		});
	}

	private CompletableFuture<Boolean> sendSimpleCommandAsync(
			final MineRadioConfig config,
			final String method,
			final String endpoint,
			final boolean setsPlaying,
			final boolean targetPreferredDevice
	) {
		return CompletableFuture.supplyAsync(() -> {
			if (!ensureAccessToken(config)) {
				return executeLocalFallbackSync(endpoint, setsPlaying);
			}
			try {
				String url = "https://api.spotify.com/v1/me/player/" + endpoint;
				if (targetPreferredDevice) {
					SpotifyDevice target = resolveTargetDeviceSync(false);
					if (target != null) {
						url += "?device_id=" + urlEnc(target.id());
					}
				}
				HttpUtil.Response resp = HttpUtil.request(method, url, authHeaders(false), "", 6000);
				if (resp.statusCode == 204 || resp.statusCode == 200) {
					this.spotifyPlaying = setsPlaying;
					return true;
				}
				if (resp.statusCode == 403) {
					this.premiumRequired = true;
					this.activeDeviceLabel = "PC: Spotify";
					this.activeDeviceIsComputer = true;
					this.statusMessage = "Switched to Spotify Desktop controls";
					return executeLocalFallbackSync(endpoint, setsPlaying);
				}
				if (!setsPlaying && resp.statusCode == 404) {
					this.spotifyPlaying = false;
				}
			} catch (Exception ignored) {
			}
			return false;
		});
	}

	private boolean executeLocalFallbackSync(String endpoint, boolean setsPlaying) {
		boolean ok;
		if ("pause".equals(endpoint)) {
			ok = this.localMedia.pauseAsync().join();
		} else if ("play".equals(endpoint)) {
			ok = this.localMedia.playAsync().join();
		} else if ("next".equals(endpoint)) {
			ok = this.localMedia.nextAsync().join();
		} else if ("previous".equals(endpoint)) {
			ok = this.localMedia.previousAsync().join();
		} else {
			ok = false;
		}
		if (ok && ("play".equals(endpoint) || "pause".equals(endpoint))) {
			this.spotifyPlaying = setsPlaying;
		}
		return ok;
	}

	public CompletableFuture<NowPlaying> pollLocalSpotifyAsync() {
		return this.localMedia.pollAsync().thenApply(this::applyLocalMediaState);
	}

	private NowPlaying applyLocalMediaState(LocalMediaProvider.LocalMediaState state) {
		if (state == null || !state.detected()) {
			this.lastLocalNowPlaying = null;
			this.lastLocalAlbum = "";
			if (!isBlank(this.accessToken)) {
				return null;
			}
			this.spotifyPlaying = false;
			this.activeDeviceLabel = "";
			this.activeDeviceIsComputer = false;
			return null;
		}
		this.spotifyPlaying = state.playing();
		this.lastLocalAlbum = state.album() != null ? state.album().trim() : "";
		if (state.volumePercent() >= 0) {
			updateSyncedVolumeFromSpotify(state.volumePercent());
		}
		if (isBlank(this.accessToken) || this.premiumRequired) {
			this.activeDeviceLabel = "PC: Spotify";
			this.activeDeviceIsComputer = true;
		}
		String title = isBlank(state.title()) ? "Spotify Desktop" : state.title();
		String artist = isBlank(state.artist()) ? (state.playing() ? "Playing" : "Paused") : state.artist();
		NowPlaying np = new NowPlaying(title, artist, state.playing(), state.artUrl());
		this.lastLocalNowPlaying = np;
		return np;
	}

	public CompletableFuture<NowPlaying> fetchCurrentlyPlayingAsync(final MineRadioConfig config) {
		if (!isConnected(config)) {
			return pollLocalSpotifyAsync();
		}
		return CompletableFuture.supplyAsync(() -> {
			if (!ensureAccessToken(config)) {
				return pollLocalSpotifyAsync().join();
			}
			try {
				HttpUtil.Response resp = HttpUtil.request("GET", "https://api.spotify.com/v1/me/player", authHeaders(false), null, 6000);
				if (resp.statusCode == 200 && !isBlank(resp.body)) {
					JsonObject root = new JsonParser().parse(resp.body).getAsJsonObject();
					boolean playing = root.has("is_playing") && !root.get("is_playing").isJsonNull()
							&& root.get("is_playing").getAsBoolean();
					this.spotifyPlaying = playing;
					if (root.has("shuffle_state") && !root.get("shuffle_state").isJsonNull()) {
						this.shuffleEnabled = root.get("shuffle_state").getAsBoolean();
					}
					if (!this.premiumRequired && root.has("device") && root.get("device").isJsonObject()) {
						JsonObject dev = root.getAsJsonObject("device");
						if (dev.has("volume_percent") && !dev.get("volume_percent").isJsonNull()) {
							updateSyncedVolumeFromSpotify(dev.get("volume_percent").getAsInt());
						}
						String devName = getStr(dev, "name");
						String devType = getStr(dev, "type");
						String devId = getStr(dev, "id");
						if (!isBlank(devName) && (isBlank(this.preferredDeviceId) || devId.equals(this.preferredDeviceId))) {
							boolean isComp = "Computer".equalsIgnoreCase(devType);
							String prefix = isComp ? "PC" : ("Smartphone".equalsIgnoreCase(devType) ? "PHONE" : devType.toUpperCase());
							this.activeDeviceLabel = prefix + ": " + devName;
							this.activeDeviceIsComputer = isComp;
						}
					} else if (this.premiumRequired) {
						LocalMediaProvider.LocalMediaState st = this.localMedia.pollAsync().join();
						if (st != null && st.detected() && st.volumePercent() >= 0) {
							updateSyncedVolumeFromSpotify(st.volumePercent());
						}
						this.activeDeviceLabel = "PC: Spotify";
						this.activeDeviceIsComputer = true;
					}
					if (root.has("item") && root.get("item").isJsonObject()) {
						JsonObject item = root.getAsJsonObject("item");
						String title = getStr(item, "name");
						if (isBlank(title)) { title = "Unknown"; }
						StringBuilder artists = new StringBuilder();
						if (item.has("artists") && item.get("artists").isJsonArray()) {
							for (JsonElement a : item.getAsJsonArray("artists")) {
								if (artists.length() > 0) { artists.append(", "); }
								artists.append(getStr(a.getAsJsonObject(), "name"));
							}
						}
						String artUrl = "";
						if (item.has("album") && item.get("album").isJsonObject()) {
							artUrl = extractImageUrl(item.getAsJsonObject("album"), true);
						}
						return new NowPlaying(title, artists.toString(), playing, artUrl);
					}
				} else if (resp.statusCode == 204 || resp.statusCode == 403) {
					NowPlaying local = pollLocalSpotifyAsync().join();
					if (local != null) {
						return local;
					}
					this.spotifyPlaying = false;
				}
			} catch (Exception ignored) {
			}
			return null;
		});
	}

	private boolean exchangeCode(MineRadioConfig config, String code, String verifier) {
		try {
			String form = "grant_type=authorization_code"
					+ "&code=" + urlEnc(code)
					+ "&redirect_uri=" + urlEnc(REDIRECT_URI)
					+ "&client_id=" + urlEnc(config.spotifyClientId.trim())
					+ "&code_verifier=" + urlEnc(verifier);
			return handleTokenResponse(config, form);
		} catch (Exception e) {
			this.statusMessage = "Token exchange failed: " + e.getMessage();
			return false;
		}
	}

	private boolean ensureAccessToken(MineRadioConfig config) {
		if (!isBlank(this.accessToken) && System.currentTimeMillis() < this.tokenExpiresAtMs - 30000L) {
			return true;
		}
		if (isBlank(config.spotifyClientId) || isBlank(config.spotifyRefreshToken)) {
			return false;
		}
		try {
			String form = "grant_type=refresh_token"
					+ "&refresh_token=" + urlEnc(config.spotifyRefreshToken.trim())
					+ "&client_id=" + urlEnc(config.spotifyClientId.trim());
			return handleTokenResponse(config, form);
		} catch (Exception e) {
			return false;
		}
	}

	private boolean handleTokenResponse(MineRadioConfig config, String formBody) throws Exception {
		Map<String, String> headers = new HashMap<String, String>();
		headers.put("Content-Type", "application/x-www-form-urlencoded");
		HttpUtil.Response resp = HttpUtil.request("POST", "https://accounts.spotify.com/api/token", headers, formBody, 8000);
		if (resp.statusCode != 200) {
			this.statusMessage = "Spotify auth HTTP " + resp.statusCode;
			return false;
		}
		JsonObject obj = new JsonParser().parse(resp.body).getAsJsonObject();
		this.accessToken = obj.get("access_token").getAsString();
		long expiresIn = obj.has("expires_in") ? obj.get("expires_in").getAsLong() : 3600L;
		this.tokenExpiresAtMs = System.currentTimeMillis() + expiresIn * 1000L;
		if (obj.has("refresh_token") && !obj.get("refresh_token").isJsonNull()) {
			config.spotifyRefreshToken = obj.get("refresh_token").getAsString();
			config.save();
		}
		this.statusMessage = "Connected to Spotify";
		return true;
	}

	private void stopPendingServer() {
		HttpServer s = this.pendingServer;
		this.pendingServer = null;
		if (s != null) {
			s.stop(0);
		}
	}

	private static int extractTrackCount(JsonObject obj) {
		if (obj.has("tracks") && obj.get("tracks").isJsonObject()) {
			JsonObject t = obj.getAsJsonObject("tracks");
			if (t.has("total") && !t.get("total").isJsonNull()) { return t.get("total").getAsInt(); }
		}
		if (obj.has("items") && obj.get("items").isJsonObject()) {
			JsonObject t = obj.getAsJsonObject("items");
			if (t.has("total") && !t.get("total").isJsonNull()) { return t.get("total").getAsInt(); }
		}
		return -1;
	}

	private static String extractImageUrl(JsonObject obj, boolean preferSmall) {
		if (obj == null || !obj.has("images") || !obj.get("images").isJsonArray()) {
			return "";
		}
		JsonArray images = obj.getAsJsonArray("images");
		if (images.size() == 0) {
			return "";
		}
		String fallback = "";
		String best = "";
		int bestWidth = preferSmall ? Integer.MAX_VALUE : -1;
		for (JsonElement el : images) {
			if (!el.isJsonObject()) { continue; }
			JsonObject img = el.getAsJsonObject();
			String url = getStr(img, "url");
			if (isBlank(url)) { continue; }
			if (isBlank(fallback)) { fallback = url; }
			int w = img.has("width") && !img.get("width").isJsonNull() ? img.get("width").getAsInt() : 0;
			if (preferSmall) {
				if (w >= 64 && w < bestWidth) { bestWidth = w; best = url; }
			} else {
				if (w >= 160 && w <= 400) { return url; }
				if (w > bestWidth) { bestWidth = w; best = url; }
			}
		}
		return !isBlank(best) ? best : fallback;
	}

	private static String getLocalHostNameLower() {
		try {
			String host = InetAddress.getLocalHost().getHostName();
			return host != null ? host.trim().toLowerCase() : "";
		} catch (Exception e) {
			return "";
		}
	}

	private static String getStr(JsonObject obj, String key) {
		return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
	}

	private static boolean isBlank(String s) {
		return s == null || s.trim().isEmpty();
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
		try {
			return URLEncoder.encode(s, "UTF-8");
		} catch (Exception e) {
			return s;
		}
	}

	private static String extractQueryParam(String query, String key) {
		if (query == null) { return null; }
		for (String part : query.split("&")) {
			String[] kv = part.split("=", 2);
			if (kv.length == 2 && kv[0].equals(key)) { return kv[1]; }
		}
		return null;
	}
}
