package com.mineradio6.provider;

import com.mineradio6.config.MineRadioConfig;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;

/** Synthetic credentials and loopback callbacks only. No saved config or desktop command. */
public final class SpotifyProviderTest {
	private static final String TOKEN = "{\"access_token\":\"test-access\",\"expires_in\":3600}";
	private static final String PLAYLISTS = """
			{"items":[{"id":"test","uri":"spotify:playlist:test","name":"List","items":{"total":1}}]}
			""";
	private static final String PLAYER = """
			{"is_playing":true,"item":{"name":"Example","artists":[{"name":"Artist"}]},
			 "device":{"type":"Computer","id":"pc","name":"Desktop","volume_percent":46}}
			""";
	private static final String DEVICES = """
			{"devices":[{"id":"pc","name":"Desktop","type":"Computer","is_active":true,"volume_percent":46},
			 {"id":"skip","is_restricted":true},
			 {"id":"phone","type":"Smartphone","name":"Mobile","volume_percent":30}]}
			""";

	public static void run() throws Exception {
		testPkce();
		testDisconnectDuringLogin();
		testExpiredGrant();
		testApi();
		testStaleAuthorization(false);
		testStaleAuthorization(true);
		testRateLimit();
		System.out.println("Spotify loopback login, API, token race, device and volume checks passed.");
	}

	private static void testPkce() throws Exception {
		FakeClient http = new FakeClient();
		SpotifyProvider spotify = new SpotifyProvider(http, 0);
		MineRadioConfig config = new MineRadioConfig();
		config.spotifyClientId = "synthetic-client";
		AtomicInteger connected = new AtomicInteger();
		try (HttpClient loopback = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
				.connectTimeout(Duration.ofSeconds(2)).build()) {
			Login cancelled = login(spotify, config, connected);
			check(cancelled.callback(loopback, "state=" + cancelled.state + "&error=access_denied") == 200,
					"Cancelled OAuth response");
			check(!spotify.isConnected(config) && connected.get() == 0 && spotify.getStatusMessage().contains("cancelled"),
					"Cancellation accepted as a sign-in");

			Login refused = login(spotify, config, connected);
			http.expect("POST /api/token", 400, "{}");
			check(refused.callback(loopback, "state=" + refused.state + "&code=expired") == 200
					&& spotify.getStatusMessage().contains("400") && !spotify.isConnected(config) && connected.get() == 0,
					"Failed token exchange committed login");

			Login current = login(spotify, config, connected);
			check(!current.state.equals(cancelled.state), "New authorization reused state");
			check(current.callback(loopback, "code=synthetic") == 400, "Accepted missing state");
			check(current.callback(loopback, "state=" + cancelled.state + "&code=synthetic") == 400, "Accepted stale state");
			String valid = "state=" + current.state + "&code=synthetic";
			Login wrongPath = new Login(URI.create(current.redirect + "/extra"), current.state);
			check(wrongPath.callback(loopback, valid) == 400, "Accepted a callback on the wrong path");
			HttpRequest post = HttpRequest.newBuilder(URI.create(current.redirect + "?" + valid))
					.timeout(Duration.ofSeconds(4)).POST(HttpRequest.BodyPublishers.noBody()).build();
			check(loopback.send(post, HttpResponse.BodyHandlers.discarding()).statusCode() == 400, "Accepted a callback via POST");
			check(connected.get() == 0 && !spotify.isConnected(config), "Mismatched state committed credentials");
			http.verify();

			// Omitting refresh_token keeps the new access token entirely in memory.
			http.expect("POST /api/token", 200, TOKEN);
			check(current.callback(loopback, valid) == 200, "Valid OAuth callback");
			check(connected.get() == 1 && spotify.isConnected(config) && config.spotifyRefreshToken.isEmpty(),
					"Expected one in-memory login");
			http.expect("GET /v1/me/playlists", 200, PLAYLISTS);
			check(await(spotify.fetchPlaylistsAsync(config)).size() == 1, "OAuth access token unavailable for API request");

			Login pending = login(spotify, config, connected);
			spotify.disconnect();
			// A retired provider must release its listener immediately, even without a callback.
			try (ServerSocket probe = new ServerSocket()) {
				probe.bind(new InetSocketAddress("127.0.0.1", pending.redirect.getPort()));
			}
			check(!spotify.isConnected(config) && connected.get() == 1, "Disconnect failed to retire OAuth login");
			http.verify();
		} finally {
			spotify.shutdown();
		}
	}

	private static Login login(SpotifyProvider provider, MineRadioConfig config, AtomicInteger connected) {
		String auth = provider.startPkceLogin(config, connected::incrementAndGet);
		check(auth != null, "Could not create a loopback callback");
		Map<String, String> fields = new java.util.HashMap<>();
		for (String pair : URI.create(auth).getRawQuery().split("&")) {
			String[] field = pair.split("=", 2);
			fields.put(field[0], URLDecoder.decode(field[1], StandardCharsets.UTF_8));
		}
		check(config.spotifyClientId.equals(fields.get("client_id")) && "S256".equals(fields.get("code_challenge_method"))
				&& !fields.get("code_challenge").isBlank() && !fields.get("state").isBlank(), "Missing PKCE fields");
		URI redirect = URI.create(fields.get("redirect_uri"));
		check("http".equals(redirect.getScheme()) && "127.0.0.1".equals(redirect.getHost())
				&& redirect.getPort() > 0 && "/callback".equals(redirect.getPath()), "Expected loopback-only callback");
		return new Login(redirect, fields.get("state"));
	}

	private static void testDisconnectDuringLogin() throws Exception {
		FakeClient http = new FakeClient();
		SpotifyProvider spotify = new SpotifyProvider(http, 0);
		MineRadioConfig config = new MineRadioConfig();
		config.spotifyClientId = "synthetic-client";
		AtomicInteger connected = new AtomicInteger();
		Gate token = http.block("POST /api/token", 200, TOKEN);
		try (HttpClient loopback = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
			Login pending = login(spotify, config, connected);
			URI uri = URI.create(pending.redirect + "?state=" + pending.state + "&code=synthetic");
			var callback = loopback.sendAsync(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6)).build(),
					HttpResponse.BodyHandlers.discarding());
			token.awaitRequest();
			try {
				// A blocked token transport must never keep the client waiting for the HTTP dispatcher.
				CompletableFuture.runAsync(spotify::disconnect).get(2, TimeUnit.SECONDS);
			} finally {
				token.release.countDown();
			}
			await(callback.handle((response, error) -> null));
			check(!spotify.isConnected(config) && connected.get() == 0, "Disconnect accepted an in-flight login");
			http.verify();
		} finally {
			token.release.countDown();
			spotify.shutdown();
		}
	}

	private static void testExpiredGrant() throws Exception {
		FakeClient http = new FakeClient();
		SpotifyProvider spotify = new SpotifyProvider(http);
		MineRadioConfig config = credentials();
		try {
			http.expect("POST /api/token", 400, "{\"error\":\"invalid_grant\"}");
			check(await(spotify.fetchPlaylistsAsync(config)).isEmpty() && !spotify.isConnected(config),
					"Rejected refresh grant still marked as connected");
			http.verify();
		} finally {
			spotify.shutdown();
		}
	}

	private record Login(URI redirect, String state) {
		int callback(HttpClient loopback, String query) throws IOException, InterruptedException {
			HttpRequest request = HttpRequest.newBuilder(URI.create(redirect + "?" + query))
					.timeout(Duration.ofSeconds(4)).GET().build();
			return loopback.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
		}
	}

	private static MineRadioConfig credentials() {
		MineRadioConfig config = new MineRadioConfig();
		config.spotifyClientId = "example";
		config.spotifyRefreshToken = "test-refresh";
		return config;
	}

	private static void testApi() throws Exception {
		FakeClient http = new FakeClient();
		SpotifyProvider spotify = new SpotifyProvider(http);
		MineRadioConfig config = credentials();
		try {
			Gate token = http.block("POST /api/token", 200, TOKEN);
			http.expect("GET /v1/me/playlists", 200, PLAYLISTS);
			http.expect("GET /v1/me/playlists", 200, PLAYLISTS);
			var first = spotify.fetchPlaylistsAsync(config);
			token.awaitRequest();
			var second = spotify.fetchPlaylistsAsync(config);
			token.release.countDown();
			check(await(first).getFirst().trackCount() == 1 && await(second).size() == 1, "Concurrent token refresh");
			http.expect("GET /v1/playlists/test/items", 404, "");
			http.expect("GET /v1/playlists/test/tracks", 200, """
					{"items":[{"track":{"name":"Song","uri":"spotify:track:test"}}]}
					""");
			check(await(spotify.fetchPlaylistTracksAsync(config, "test")).size() == 1, "Legacy playlist endpoint");

			http.expect("GET /v1/me/player", 200, PLAYER);
			var playback = await(spotify.fetchCurrentlyPlayingAsync(config));
			check(spotify.getLastNowPlaying() == null, "Background HTTP response committed before client accepted it");
			spotify.acceptPlayback(playback);
			check(spotify.isSpotifyPlaying() && spotify.getDeviceVolumePercent() == 46, "Playback snapshot");
			for (int failure : new int[] { 0, 503, 401 }) {
				http.expect("GET /v1/me/player", failure, "");
				try {
					await(spotify.fetchCurrentlyPlayingAsync(config));
					throw new AssertionError("Expected player failure " + failure);
				} catch (ExecutionException expected) {
					check(expected.getCause() instanceof IOException, "Unexpected player failure " + expected);
				}
				check(spotify.isSpotifyPlaying() && spotify.getLastNowPlaying().title().equals("Example"), "False pause after error");
			}
			http.expect("POST /api/token", 200, TOKEN);
			http.expect("GET /v1/me/player/devices", 200, DEVICES);
			await(spotify.fetchDevicesAsync(config));
			check(spotify.isActiveDeviceComputer(), "Active device");
			http.expect("GET /v1/me/player/devices", 200, DEVICES);
			http.expect("PUT /v1/me/player", 204, null);
			check(await(spotify.cycleTargetDeviceAsync(config)).id().equals("phone"), "Restricted device selected");

			Gate volume = http.block("PUT /v1/me/player/volume?volume_percent=0&device_id=phone", 204, null);
			http.expect("PUT /v1/me/player/volume?volume_percent=100&device_id=phone", 204, null);
			var initial = spotify.setVolumePercentAsync(config, -5);
			volume.awaitRequest();
			for (int i = 1; i <= 30; i++) {
				spotify.setVolumePercentAsync(config, i);
			}
			var last = spotify.setVolumePercentAsync(config, 105);
			volume.release.countDown();
			await(initial);
			await(last);
			check(spotify.getDeviceVolumePercent() == 100, "Latest volume lost");
			http.expect("POST /v1/me/player/next?device_id=phone", 404, null);
			http.expect("GET /v1/me/player/devices", 200, DEVICES);
			http.expect("POST /v1/me/player/next?device_id=pc", 204, null);
			check(await(spotify.nextTrackAsync(config)), "Stale device refresh");
			http.expect("PUT /v1/me/player/shuffle", 403, null);
			check(!await(spotify.toggleShuffleAsync(config)) && spotify.isPremiumRequired(), "403 did not switch to local mode");
			http.verify();
		} finally {
			spotify.shutdown();
		}
	}

	private static void testStaleAuthorization(boolean disconnect) throws Exception {
		FakeClient http = new FakeClient();
		SpotifyProvider spotify = new SpotifyProvider(http);
		MineRadioConfig config = credentials();
		try {
			Gate token = http.block("POST /api/token", 200, TOKEN);
			var pending = spotify.fetchPlaylistsAsync(config);
			token.awaitRequest();
			if (disconnect) {
				spotify.disconnect();
			}
			config.spotifyClientId = "replacement";
			config.spotifyRefreshToken = "";
			token.release.countDown();
			check(await(pending).isEmpty() && !spotify.isConnected(config), "Late token accepted for a different client");
			http.verify();
		} finally {
			spotify.shutdown();
		}
	}

	private static void testRateLimit() throws Exception {
		FakeClient http = new FakeClient();
		SpotifyProvider spotify = new SpotifyProvider(http);
		MineRadioConfig config = credentials();
		try {
			http.expect("POST /api/token", 200, TOKEN);
			http.expect("GET /v1/me/playlists", 429, "");
			check(await(spotify.fetchPlaylistsAsync(config)).isEmpty(), "HTTP 429");
			check(await(spotify.fetchPlaylistsAsync(config)).isEmpty(), "Requests during Retry-After");
			http.verify();
		} finally {
			spotify.shutdown();
		}
	}

	private static <T> T await(CompletableFuture<T> future) throws Exception {
		return future.get(5, TimeUnit.SECONDS);
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static final class Gate {
		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);

		void awaitRequest() throws InterruptedException {
			check(entered.await(5, TimeUnit.SECONDS), "Timed out waiting for API request");
		}
	}

	private record Step(String endpoint, int status, String body, Gate gate) {}

	private static final class FakeClient extends HttpClient {
		private final Queue<Step> steps = new ConcurrentLinkedQueue<>();
		private volatile String mismatch;

		void expect(String endpoint, int status, String body) {
			steps.add(new Step(endpoint, status, body, null));
		}

		Gate block(String endpoint, int status, String body) {
			Gate gate = new Gate();
			steps.add(new Step(endpoint, status, body, gate));
			return gate;
		}

		void verify() {
			check(mismatch == null, mismatch);
			check(steps.isEmpty(), "Missing request " + steps.peek());
		}

		@Override
		@SuppressWarnings("unchecked")
		public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException, InterruptedException {
			Step step = steps.poll();
			String endpoint = request.method() + " " + request.uri().getPath();
			String query = request.uri().getRawQuery();
			if (step == null || !(step.endpoint.equals(endpoint) || step.endpoint.equals(endpoint + "?" + query))
					|| request.timeout().isEmpty() || request.timeout().get().compareTo(Duration.ofSeconds(6)) > 0
					|| (!endpoint.equals("POST /api/token")
							&& !request.headers().firstValue("Authorization").orElse("").equals("Bearer test-access"))) {
				mismatch = "Unexpected endpoint, timeout or authorization for " + endpoint + "?" + query + ", expected " + step;
				throw new AssertionError(mismatch);
			}
			if (step.gate != null) {
				step.gate.entered.countDown();
				check(step.gate.release.await(5, TimeUnit.SECONDS), "Fixture did not release " + endpoint);
			}
			if (step.status == 0) {
				throw new HttpTimeoutException("Fixture timeout");
			}
			return new Reply<>(request, step.status, (T) step.body);
		}

		public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
		public Optional<Duration> connectTimeout() { return Optional.empty(); }
		public Redirect followRedirects() { return Redirect.NEVER; }
		public Optional<ProxySelector> proxy() { return Optional.empty(); }
		public SSLContext sslContext() { throw new UnsupportedOperationException(); }
		public SSLParameters sslParameters() { throw new UnsupportedOperationException(); }
		public Optional<Authenticator> authenticator() { return Optional.empty(); }
		public Version version() { return Version.HTTP_1_1; }
		public Optional<Executor> executor() { return Optional.empty(); }
		public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
			try {
				return CompletableFuture.completedFuture(send(req, handler));
			} catch (Exception e) {
				return CompletableFuture.failedFuture(e);
			}
		}
		public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest req, HttpResponse.BodyHandler<T> handler,
				HttpResponse.PushPromiseHandler<T> push) {
			throw new UnsupportedOperationException();
		}
	}

	private record Reply<T>(HttpRequest request, int statusCode, T body) implements HttpResponse<T> {
		public HttpHeaders headers() {
			return HttpHeaders.of(Map.of("Retry-After", List.of("10")), (k, v) -> true);
		}
		public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
		public Optional<SSLSession> sslSession() { return Optional.empty(); }
		public URI uri() { return request.uri(); }
		public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
	}
}
