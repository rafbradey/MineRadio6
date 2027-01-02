package com.mineradio6;

import com.mineradio6.audio.RadioAudioEngine;
import com.mineradio6.config.MineRadioConfig;
import com.mineradio6.config.RadioStation;
import com.mineradio6.provider.RadioBrowserProvider;
import com.mineradio6.provider.SpotifyProvider;
import com.mineradio6.ui.CoverArtCache;
import com.mineradio6.ui.MineRadioScreen;
import com.mineradio6.ui.RadioToastOverlay;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(MineRadio6Client.MOD_ID)
public final class MineRadio6Client {
	public static final String MOD_ID = "mineradio6";
	public static final Logger LOGGER = LoggerFactory.getLogger("MineRadio6");

	private static final String KEY_CATEGORY = "key.categories.mineradio6";

	public static final class SessionState {
		public MineRadioScreen.RailMode activeMode = MineRadioScreen.RailMode.RADIO;
		public List<RadioBrowserProvider.DiscoveredStation> discoveredStations = new ArrayList<>();
		public List<SpotifyProvider.SpotifyPlaylist> spotifyPlaylists = new ArrayList<>();
		public Map<String, List<SpotifyProvider.SpotifyTrack>> spotifyTracksCache = new HashMap<>();
		public String activeGenreChip = "";
		public String lastSearchQuery = "";
		public int selectedDiscoverIdx = 0;
		public int selectedFavoriteIdx = 0;
		public int selectedSpotifyIdx = 0;
	}

	private static MineRadioConfig config;
	private static RadioAudioEngine audioEngine;
	private static RadioBrowserProvider radioBrowser;
	private static SpotifyProvider spotifyProvider;
	private static RadioToastOverlay toastOverlay;
	private static final SessionState sessionState = new SessionState();

	private static KeyMapping openRadioKey;
	private static KeyMapping nextStationKey;
	private static KeyMapping prevStationKey;
	private static KeyMapping toggleMuteKey;

	private static long reopenCooldownUntilMs = 0L;
	private static SpotifyPlayback playback;
	private static final int SPOTIFY_GREEN = 0xFF1DB954;

	public MineRadio6Client() {
		if (FMLEnvironment.dist != Dist.CLIENT) {
			return;
		}
		MineRadioConfig.initConfigDir(FMLPaths.CONFIGDIR.get());
		config = MineRadioConfig.load();
		audioEngine = new RadioAudioEngine();
		audioEngine.setVolume(config.volume);
		radioBrowser = new RadioBrowserProvider();
		spotifyProvider = new SpotifyProvider();
		toastOverlay = new RadioToastOverlay();
		playback = new SpotifyPlayback(r -> Minecraft.getInstance().execute(r), System::currentTimeMillis,
				refresh -> refresh ? spotifyProvider.refreshSpotifyAsync(config) : spotifyProvider.fetchCurrentlyPlayingAsync(config),
				new SpotifyPlayback.Listener() {
					@Override
					public void publish(SpotifyProvider.Playback snapshot, boolean forceToast) {
						syncSpotify(snapshot, forceToast);
					}

					@Override
					public void failed(String message) {
						toastOverlay.show("SPOTIFY", message, "Check Spotify Desktop or refresh", SPOTIFY_GREEN);
					}
				});

		audioEngine.setListener((station, title, artist, accent, artworkUrl) ->
				toastOverlay.show(station, title, artist, accent, artworkUrl)
		);

		IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
		modEventBus.addListener(this::onRegisterKeys);
		modEventBus.addListener(this::onRegisterGuiOverlays);

		MinecraftForge.EVENT_BUS.addListener(this::onClientTickEvent);

		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				stopAllAudio();
			} catch (Exception ignored) {
			}
		}, "MineRadio6-Shutdown"));

		LOGGER.info("MineRadio 6 (Forge 1.20.1) initialized with {} live stations.", config.getAllStations().size());
	}

	private void onRegisterKeys(RegisterKeyMappingsEvent event) {
		openRadioKey = new KeyMapping(
				"key.mineradio6.open_radio",
				InputConstants.Type.KEYSYM,
				InputConstants.KEY_R,
				KEY_CATEGORY
		);
		nextStationKey = new KeyMapping(
				"key.mineradio6.next_station",
				InputConstants.Type.KEYSYM,
				InputConstants.KEY_RBRACKET,
				KEY_CATEGORY
		);
		prevStationKey = new KeyMapping(
				"key.mineradio6.prev_station",
				InputConstants.Type.KEYSYM,
				InputConstants.KEY_LBRACKET,
				KEY_CATEGORY
		);
		toggleMuteKey = new KeyMapping(
				"key.mineradio6.toggle_radio",
				InputConstants.Type.KEYSYM,
				InputConstants.KEY_BACKSLASH,
				KEY_CATEGORY
		);
		event.register(openRadioKey);
		event.register(nextStationKey);
		event.register(prevStationKey);
		event.register(toggleMuteKey);
	}

	private void onRegisterGuiOverlays(RegisterGuiOverlaysEvent event) {
		event.registerAboveAll("now_playing_toast",
				(gui, guiGraphics, partialTick, screenWidth, screenHeight) -> toastOverlay.render(guiGraphics));
	}

	private void onClientTickEvent(TickEvent.ClientTickEvent event) {
		Minecraft client = Minecraft.getInstance();
		if (client == null) {
			return;
		}
		if (event.phase == TickEvent.Phase.START) {
			syncMovementWhileTuning(client);
		} else if (event.phase == TickEvent.Phase.END) {
			onClientTick(client);
		}
	}

	private static boolean movementContextsWrapped = false;

	private static void ensureMovementContextsWrapped(Minecraft client) {
		if (movementContextsWrapped || client == null || client.options == null) {
			return;
		}
		movementContextsWrapped = true;
		KeyMapping[] moveKeys = {
				client.options.keyUp,
				client.options.keyDown,
				client.options.keyLeft,
				client.options.keyRight,
				client.options.keyJump,
				client.options.keyShift,
				client.options.keySprint
		};
		for (KeyMapping mapping : moveKeys) {
			final IKeyConflictContext original = mapping.getKeyConflictContext();
			mapping.setKeyConflictContext(new IKeyConflictContext() {
				@Override
				public boolean isActive() {
					Minecraft mc = Minecraft.getInstance();
					if (mc != null && mc.screen instanceof MineRadioScreen radioScreen && !radioScreen.isTypingInTextBox()) {
						return true;
					}
					return original.isActive();
				}

				@Override
				public boolean conflicts(IKeyConflictContext other) {
					return original.conflicts(other);
				}
			});
		}
	}

	private void syncMovementWhileTuning(Minecraft client) {
		ensureMovementContextsWrapped(client);
		if (client.player == null || !(client.screen instanceof MineRadioScreen radioScreen)) {
			return;
		}
		boolean allowMove = !radioScreen.isTypingInTextBox();
		long window = client.getWindow().getWindow();
		KeyMapping[] moveKeys = {
				client.options.keyUp,
				client.options.keyDown,
				client.options.keyLeft,
				client.options.keyRight,
				client.options.keyJump,
				client.options.keyShift,
				client.options.keySprint
		};
		for (KeyMapping mapping : moveKeys) {
			if (!allowMove) {
				mapping.setDown(false);
				continue;
			}
			InputConstants.Key bound = mapping.getKey();
			if (bound.getType() == InputConstants.Type.KEYSYM && bound.getValue() != InputConstants.UNKNOWN.getValue()) {
				mapping.setDown(InputConstants.isKeyDown(window, bound.getValue()));
			}
		}
	}

	private void onClientTick(Minecraft client) {
		if (client == null) {
			return;
		}
		if (config.duckVanillaMusic && audioEngine.isPlayingOrConnecting()) {
			client.getMusicManager().stopPlaying();
		}

		if (client.level == null && audioEngine.isLiveRadioStreaming()) {
			audioEngine.stop();
		}

		if (client.player == null || openRadioKey == null) {
			return;
		}

		long now = System.currentTimeMillis();
		if (spotifyProvider.consumeExpiredLogin(config)) {
			playback.invalidate();
			clearSpotifyLibrary();
			if ("SPOTIFY".equals(audioEngine.getCurrentSourceTag())) {
				audioEngine.stop();
				toastOverlay.clear();
			}
			if (client.screen instanceof MineRadioScreen screen) {
				screen.spotifyLoginExpired();
			}
		}
		boolean spotifyScreen = client.screen instanceof MineRadioScreen
				&& sessionState.activeMode == MineRadioScreen.RailMode.SPOTIFY;
		boolean active = spotifyProvider.isAnySpotifyAvailable(config) || sessionState.activeMode == MineRadioScreen.RailMode.SPOTIFY;
		playback.tick(spotifyScreen ? 1500L : active ? 2500L : 6000L, audioEngine.isLiveRadioStreaming() && !spotifyScreen);

		if (config.holdToOpen) {
			while (openRadioKey.consumeClick()) {
			}
			boolean physicallyDown = isOpenRadioKeyPhysicallyDown();
			if (physicallyDown && client.screen == null && now >= reopenCooldownUntilMs) {
				client.setScreen(new MineRadioScreen(config, audioEngine, radioBrowser, spotifyProvider));
			} else if (!physicallyDown && client.screen instanceof MineRadioScreen radioScreen
					&& !radioScreen.isTypingInTextBox() && !radioScreen.isInDrawer()) {
				client.setScreen(null);
			}
		} else {
			while (openRadioKey.consumeClick()) {
				if (client.screen == null && now >= reopenCooldownUntilMs) {
					client.setScreen(new MineRadioScreen(config, audioEngine, radioBrowser, spotifyProvider));
				}
			}
		}

		while (nextStationKey.consumeClick()) {
			quickCycleStation(1);
		}
		while (prevStationKey.consumeClick()) {
			quickCycleStation(-1);
		}
		while (toggleMuteKey.consumeClick()) {
			toggleQuickPower();
		}
	}

	private static void toggleQuickPower() {
		if (isPlaying()) {
			stopAllAudio();
			toastOverlay.show("MINERADIO 6", "RADIO OFF", "Press [\\] or [R] to resume", 0xFFB8C0CF);
		} else if (useSpotify()) {
			setSpotifyPlaying(true);
		} else {
			List<RadioStation> stations = config.getAllStations();
			if (!stations.isEmpty()) {
				playLiveStationExclusive(stations.get(Math.floorMod(config.lastStationIndex, stations.size())), "LIVE RADIO");
			}
		}
	}

	public static boolean isPlaying() {
		return audioEngine.isLiveRadioStreaming() || spotifyPlaying();
	}

	public static boolean spotifyPlaying() {
		return playback.expectsPlayback(spotifyProvider.isSpotifyPlaying()
				|| ("SPOTIFY".equals(audioEngine.getCurrentSourceTag()) && audioEngine.isPlayingOrConnecting()));
	}

	private static boolean useSpotify() {
		return !audioEngine.isLiveRadioStreaming() && (sessionState.activeMode == MineRadioScreen.RailMode.SPOTIFY
				|| spotifyProvider.isSpotifyPlaying()
				|| ("SPOTIFY".equals(audioEngine.getCurrentSourceTag()) && spotifyProvider.isAnySpotifyAvailable(config)));
	}

	public static void requestSpotifyPoll() {
		playback.request();
	}

	public static void refreshSpotify(Consumer<SpotifyProvider.Playback> callback) {
		playback.refresh(callback);
	}

	public static SpotifyProvider changeSpotifyClientId(String id) {
		playback.replaceProvider();
		spotifyProvider.disconnect();
		toastOverlay.clear();
		if ("SPOTIFY".equals(audioEngine.getCurrentSourceTag())) {
			audioEngine.stop();
		}
		config.spotifyClientId = id;
		config.spotifyRefreshToken = "";
		config.save();
		spotifyProvider = new SpotifyProvider();
		clearSpotifyLibrary();
		return spotifyProvider;
	}

	private static void clearSpotifyLibrary() {
		sessionState.spotifyPlaylists = List.of();
		sessionState.spotifyTracksCache.clear();
		sessionState.selectedSpotifyIdx = 0;
	}

	public static void spotifyLoggedIn(SpotifyProvider owner) {
		Minecraft client = Minecraft.getInstance();
		client.execute(() -> {
			if (owner == spotifyProvider && owner.isConnected(config)) {
				playback.invalidate();
				clearSpotifyLibrary();
				if (client.screen instanceof MineRadioScreen screen) {
					screen.spotifyLoggedIn();
				}
			}
		});
	}

	private static void syncSpotify(SpotifyProvider.Playback snapshot, boolean forceToast) {
		spotifyProvider.acceptPlayback(snapshot);
		if (audioEngine.isLiveRadioStreaming()) {
			return;
		}
		SpotifyProvider.NowPlaying track = snapshot.track();
		if (track == null || !track.playing()) {
			if ("SPOTIFY".equals(audioEngine.getCurrentSourceTag()) && audioEngine.isPlayingOrConnecting()) {
				audioEngine.stop();
			}
			if (track != null && forceToast) {
				toastOverlay.showSpotify(resolveSpotifyHeader(snapshot), track.title(), track.artist(), SPOTIFY_GREEN, track.imageUrl());
			} else if (track != null) {
				toastOverlay.updateArtwork(resolveSpotifyHeader(snapshot), track.title(), track.artist(), track.imageUrl());
			}
			return;
		}

		String header = resolveSpotifyHeader(snapshot);
		boolean sameTrack = "SPOTIFY".equals(audioEngine.getCurrentSourceTag()) && audioEngine.isPlayingOrConnecting()
				&& track.title().equals(audioEngine.getCurrentTitle()) && track.artist().equals(audioEngine.getCurrentArtist());
		if (!sameTrack || !header.equals(audioEngine.getCurrentStationName()) || !track.imageUrl().equals(audioEngine.getCurrentArtworkUrl())) {
			audioEngine.setExternalNowPlaying(header, track.title(), track.artist(), "SPOTIFY", SPOTIFY_GREEN, track.imageUrl(), false);
		}
		if (forceToast || !sameTrack) {
			toastOverlay.showSpotify(header, track.title(), track.artist(), SPOTIFY_GREEN, track.imageUrl());
		} else {
			toastOverlay.updateArtwork(header, track.title(), track.artist(), track.imageUrl());
		}
	}

	private static String resolveSpotifyHeader(SpotifyProvider.Playback snapshot) {
		if (!snapshot.contextUri().isBlank()) {
			for (var playlist : sessionState.spotifyPlaylists) {
				if (snapshot.contextUri().equals(playlist.uri())) {
					return playlist.name().toUpperCase(java.util.Locale.ROOT);
				}
			}
		}
		String album = snapshot.album();
		return !album.isBlank() && !album.equalsIgnoreCase(snapshot.track().title())
				? album.toUpperCase(java.util.Locale.ROOT) : "SPOTIFY";
	}

	public static void setSpotifyPlaying(boolean play) {
		if (play && audioEngine.isLiveRadioStreaming()) {
			toastOverlay.clear();
			audioEngine.stop();
		}
		if (!play && "SPOTIFY".equals(audioEngine.getCurrentSourceTag())) {
			toastOverlay.clear();
		}
		playback.command(play ? SpotifyPlayback.Action.PLAY : SpotifyPlayback.Action.PAUSE,
				() -> play ? spotifyProvider.resumeAsync(config) : spotifyProvider.pauseAsync(config), null);
	}

	public static void playSpotifyContext(String playlist, String track, Consumer<Boolean> feedback) {
		if (audioEngine.isLiveRadioStreaming()) {
			toastOverlay.clear();
			audioEngine.stop();
		}
		playback.command(SpotifyPlayback.Action.CONTEXT,
				() -> spotifyProvider.playTrackInContextAsync(config, playlist, track), feedback);
	}

	private static void pauseSpotifyIfActive() {
		if (playback.pausing()) {
			return;
		}
		boolean active = spotifyPlaying();
		playback.invalidate();
		if (active) {
			setSpotifyPlaying(false);
		}
	}

	public static void playLiveStationExclusive(RadioStation station, String sourceTag) {
		pauseSpotifyIfActive();
		toastOverlay.clear();
		audioEngine.playLiveStation(station, sourceTag);
	}

	public static void stopAllAudio() {
		pauseSpotifyIfActive();
		toastOverlay.clear();
		if (audioEngine.isLiveRadioStreaming() || !"SPOTIFY".equals(audioEngine.getCurrentSourceTag())) {
			audioEngine.stop();
		}
	}

	private static void quickCycleStation(int delta) {
		if (useSpotify()) {
			quickCycleSpotifyTrack(delta);
			return;
		}
		if (sessionState.activeMode == MineRadioScreen.RailMode.DISCOVER && !sessionState.discoveredStations.isEmpty()) {
			int nextIdx = Math.floorMod(sessionState.selectedDiscoverIdx + delta, sessionState.discoveredStations.size());
			sessionState.selectedDiscoverIdx = nextIdx;
			playLiveStationExclusive(sessionState.discoveredStations.get(nextIdx).toRadioStation(), "DISCOVER");
			return;
		}
		if (sessionState.activeMode == MineRadioScreen.RailMode.FAVORITES && !config.customStations.isEmpty()) {
			int nextIdx = Math.floorMod(sessionState.selectedFavoriteIdx + delta, config.customStations.size());
			sessionState.selectedFavoriteIdx = nextIdx;
			playLiveStationExclusive(config.customStations.get(nextIdx), "FAVORITES");
			return;
		}
		List<RadioStation> stations = config.getAllStations();
		if (stations.isEmpty()) {
			return;
		}
		int nextIdx = Math.floorMod(config.lastStationIndex + delta, stations.size());
		config.lastStationIndex = nextIdx;
		config.save();
		playLiveStationExclusive(stations.get(nextIdx), "LIVE RADIO");
	}

	public static void quickCycleSpotifyTrack(int delta) {
		if (audioEngine.isLiveRadioStreaming()) {
			toastOverlay.clear();
			audioEngine.stop();
		}
		playback.command(SpotifyPlayback.Action.SKIP,
				() -> delta > 0 ? spotifyProvider.nextTrackAsync(config) : spotifyProvider.previousTrackAsync(config), null);
	}

	public static int quickStep(int keyCode, int scanCode) {
		return nextStationKey != null && nextStationKey.matches(keyCode, scanCode) ? 1
				: prevStationKey != null && prevStationKey.matches(keyCode, scanCode) ? -1 : 0;
	}

	public static boolean matchesPower(int keyCode, int scanCode) {
		return toggleMuteKey != null && toggleMuteKey.matches(keyCode, scanCode);
	}

	public static boolean matchesOpenRadioKey(int keyCode, int scanCode) {
		return openRadioKey != null && openRadioKey.matches(keyCode, scanCode);
	}

	public static void activateSlowMo(Minecraft client) {
	}

	public static void restoreSlowMo(Minecraft client) {
	}

	public static boolean isSlowMoActive() {
		return false;
	}

	public static void onRadioScreenClosed(Minecraft client) {
		restoreSlowMo(client);
		reopenCooldownUntilMs = System.currentTimeMillis() + 180L;
		if (openRadioKey != null) {
			while (openRadioKey.consumeClick()) {
			}
		}
	}

	public static boolean isOpenRadioKeyPhysicallyDown() {
		if (openRadioKey == null) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getWindow() == null) {
			return false;
		}
		InputConstants.Key bound = openRadioKey.getKey();
		return bound.getType() == InputConstants.Type.KEYSYM
				&& bound.getValue() != InputConstants.UNKNOWN.getValue()
				&& InputConstants.isKeyDown(mc.getWindow().getWindow(), bound.getValue());
	}

	public static SessionState getSessionState() {
		return sessionState;
	}

	public static MineRadioConfig getConfig() {
		return config;
	}

	public static RadioAudioEngine getAudioEngine() {
		return audioEngine;
	}
}
