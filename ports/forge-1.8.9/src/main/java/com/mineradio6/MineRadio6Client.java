package com.mineradio6;

import com.mineradio6.audio.RadioAudioEngine;
import com.mineradio6.config.MineRadioConfig;
import com.mineradio6.config.RadioStation;
import com.mineradio6.provider.RadioBrowserProvider;
import com.mineradio6.provider.SpotifyProvider;
import com.mineradio6.ui.MineRadioScreen;
import com.mineradio6.ui.RadioToastOverlay;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SoundCategory;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.input.Keyboard;

@Mod(
		modid = MineRadio6Client.MOD_ID,
		name = "MineRadio 6",
		version = "1.0.0+mc1.8.9",
		clientSideOnly = true,
		acceptedMinecraftVersions = "[1.8.9]"
)
public final class MineRadio6Client {
	public static final String MOD_ID = "mineradio6";
	public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

	public static final class SessionState {
		public MineRadioScreen.RailMode activeMode = MineRadioScreen.RailMode.RADIO;
		public int selectedFavoriteIdx = 0;
		public int selectedDiscoverIdx = 0;
		public int selectedSpotifyIdx = 0;
		public String activeGenreChip = "lofi";
		public String lastSearchQuery = "";
		public List<RadioBrowserProvider.DiscoveredStation> discoveredStations = new ArrayList<RadioBrowserProvider.DiscoveredStation>();
		public List<SpotifyProvider.SpotifyPlaylist> spotifyPlaylists = new ArrayList<SpotifyProvider.SpotifyPlaylist>();
		public Map<String, List<SpotifyProvider.SpotifyTrack>> spotifyTracksCache = new HashMap<String, List<SpotifyProvider.SpotifyTrack>>();
	}

	private static MineRadioConfig config;
	private static RadioAudioEngine audioEngine;
	private static RadioBrowserProvider radioBrowser;
	private static SpotifyProvider spotifyProvider;
	private static RadioToastOverlay toastOverlay;
	private static final SessionState sessionState = new SessionState();

	private static KeyBinding openRadioKey;
	private static KeyBinding toggleRadioKey;
	private static KeyBinding nextStationKey;
	private static KeyBinding prevStationKey;
	private static KeyBinding volUpKey;
	private static KeyBinding volDownKey;

	private static float savedVanillaMusicVol = -1.0F;
	private static boolean musicDucked = false;
	private static final java.util.concurrent.atomic.AtomicLong spotifySyncGen = new java.util.concurrent.atomic.AtomicLong(0L);
	private static final java.util.concurrent.atomic.AtomicBoolean bgSpotifyPollInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);
	private static volatile long lastSpotifyActionMs = 0L;
	private static volatile long lastSpotifyPauseMs = 0L;
	private static volatile long lastBgSpotifyPollMs = 0L;

	public static MineRadioConfig getConfig() { return config; }
	public static RadioAudioEngine getAudioEngine() { return audioEngine; }
	public static RadioBrowserProvider getRadioBrowser() { return radioBrowser; }
	public static SpotifyProvider getSpotifyProvider() { return spotifyProvider; }
	public static RadioToastOverlay getToastOverlay() { return toastOverlay; }
	public static SessionState getSessionState() { return sessionState; }

	@Mod.EventHandler
	public void preInit(FMLPreInitializationEvent event) {
		MineRadioConfig.initConfigDir(event.getModConfigurationDirectory());
	}

	@Mod.EventHandler
	public void init(FMLInitializationEvent event) {
		config = MineRadioConfig.load();
		toastOverlay = new RadioToastOverlay();
		radioBrowser = new RadioBrowserProvider();
		spotifyProvider = new SpotifyProvider();

		audioEngine = new RadioAudioEngine();
		audioEngine.setListener((station, title, artist, accent, artworkUrl) -> {
			Minecraft mc = Minecraft.getMinecraft();
			if (mc != null) {
				mc.addScheduledTask(() -> toastOverlay.show(station, title, artist, accent, artworkUrl));
			}
		});
		audioEngine.setVolume(config.volume);

		String cat = "key.categories.mineradio6";
		openRadioKey = new KeyBinding("key.mineradio6.open", Keyboard.KEY_R, cat);
		toggleRadioKey = new KeyBinding("key.mineradio6.toggle", Keyboard.KEY_BACKSLASH, cat);
		nextStationKey = new KeyBinding("key.mineradio6.next", Keyboard.KEY_RBRACKET, cat);
		prevStationKey = new KeyBinding("key.mineradio6.prev", Keyboard.KEY_LBRACKET, cat);
		volUpKey = new KeyBinding("key.mineradio6.vol_up", Keyboard.KEY_NONE, cat);
		volDownKey = new KeyBinding("key.mineradio6.vol_down", Keyboard.KEY_NONE, cat);

		ClientRegistry.registerKeyBinding(openRadioKey);
		ClientRegistry.registerKeyBinding(toggleRadioKey);
		ClientRegistry.registerKeyBinding(nextStationKey);
		ClientRegistry.registerKeyBinding(prevStationKey);
		ClientRegistry.registerKeyBinding(volUpKey);
		ClientRegistry.registerKeyBinding(volDownKey);

		MinecraftForge.EVENT_BUS.register(this);

		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			if (audioEngine != null) {
				audioEngine.stop();
			}
			if (spotifyProvider != null) {
				spotifyProvider.shutdown();
			}
		}, "MineRadio6-Shutdown"));

		LOGGER.info("MineRadio 6 (Forge 1.8.9) initialized.");
	}

	public static boolean isOpenRadioKeyPhysicallyDown() {
		if (openRadioKey == null) {
			return false;
		}
		int code = openRadioKey.getKeyCode();
		return code > 0 && Keyboard.isKeyDown(code);
	}

	public static boolean matchesOpenRadioKey(int keyCode) {
		return openRadioKey != null && openRadioKey.getKeyCode() > 0 && openRadioKey.getKeyCode() == keyCode;
	}

	public static void markSpotifyAction() {
		spotifySyncGen.incrementAndGet();
		lastSpotifyPauseMs = 0L;
		long now = System.currentTimeMillis();
		lastSpotifyActionMs = now;
		lastBgSpotifyPollMs = now;
	}

	public static void markSpotifyPaused() {
		spotifySyncGen.incrementAndGet();
		lastSpotifyActionMs = 0L;
		long now = System.currentTimeMillis();
		lastSpotifyPauseMs = now;
		lastBgSpotifyPollMs = now;
	}

	public static void clearSpotifySyncGuards() {
		spotifySyncGen.incrementAndGet();
		lastSpotifyActionMs = 0L;
		lastSpotifyPauseMs = 0L;
		lastBgSpotifyPollMs = 0L;
		bgSpotifyPollInFlight.set(false);
	}

	public static void syncSpotifyFromNowPlaying(SpotifyProvider.NowPlaying np) {
		if (audioEngine == null || spotifyProvider == null || config == null || audioEngine.isLiveRadioStreaming()) {
			return;
		}
		long now = System.currentTimeMillis();
		if (np != null && np.playing()) {
			if (now - lastSpotifyPauseMs < 2000L) {
				return;
			}
			String header = resolveSpotifyHeader(np);
			audioEngine.setExternalNowPlaying(header, np.title(), np.artist(), "SPOTIFY", 0xFF1DB954, np.imageUrl());
		} else if ("SPOTIFY".equals(audioEngine.getCurrentSourceTag())
				&& audioEngine.isPlayingOrConnecting()
				&& now - lastSpotifyActionMs > 2500L) {
			audioEngine.stop();
		}
	}

	private static String resolveSpotifyHeader(SpotifyProvider.NowPlaying np) {
		if (!sessionState.spotifyPlaylists.isEmpty()) {
			String cur = "SPOTIFY".equals(audioEngine.getCurrentSourceTag()) ? audioEngine.getCurrentStationName() : "";
			if (cur != null && !cur.trim().isEmpty() && !"RADIO OFF".equalsIgnoreCase(cur)) {
				return cur;
			}
			int idx = Math.floorMod(sessionState.selectedSpotifyIdx, sessionState.spotifyPlaylists.size());
			return sessionState.spotifyPlaylists.get(idx).name().toUpperCase();
		}
		if (!spotifyProvider.isConnected(config)) {
			String album = spotifyProvider.getLastLocalAlbum();
			if (album != null && !album.trim().isEmpty() && (np == null || !album.equalsIgnoreCase(np.title()))) {
				return album.toUpperCase();
			}
		}
		return "SPOTIFY";
	}

	private static void pollSpotifyBackgroundIfDue(long now) {
		if (audioEngine == null || spotifyProvider == null || config == null || audioEngine.isLiveRadioStreaming()) {
			return;
		}
		boolean spotifyContext = sessionState.activeMode == MineRadioScreen.RailMode.SPOTIFY
				|| "SPOTIFY".equals(audioEngine.getCurrentSourceTag())
				|| spotifyProvider.isAnySpotifyAvailable(config);
		long intervalMs = spotifyContext ? 2500L : 6000L;
		if (now - lastBgSpotifyPollMs < intervalMs) {
			return;
		}
		if (!bgSpotifyPollInFlight.compareAndSet(false, true)) {
			return;
		}
		lastBgSpotifyPollMs = now;
		final long gen = spotifySyncGen.get();
		spotifyProvider.fetchCurrentlyPlayingAsync(config).whenComplete((np, err) -> {
			bgSpotifyPollInFlight.set(false);
			if (err == null && spotifySyncGen.get() == gen) {
				syncSpotifyFromNowPlaying(np);
			}
		});
	}

	public static void playLiveStationExclusive(RadioStation station, String sourceTag) {
		markSpotifyPaused();
		if (spotifyProvider != null && config != null
				&& (spotifyProvider.isConnected(config) || spotifyProvider.isSpotifyPlaying())) {
			spotifyProvider.pauseAsync(config);
		}
		audioEngine.playLiveStation(station, sourceTag);
	}

	public static void stopAllAudio() {
		markSpotifyPaused();
		audioEngine.stop();
		if (spotifyProvider != null && config != null
				&& (spotifyProvider.isConnected(config) || spotifyProvider.isSpotifyPlaying())) {
			spotifyProvider.pauseAsync(config);
		}
	}

	private static void openHud(Minecraft mc) {
		mc.displayGuiScreen(new MineRadioScreen(config, audioEngine, radioBrowser, spotifyProvider));
	}

	@SubscribeEvent
	public void onRenderOverlay(RenderGameOverlayEvent.Post event) {
		if (event.type == RenderGameOverlayEvent.ElementType.ALL && toastOverlay != null) {
			toastOverlay.render();
		}
	}

	@SubscribeEvent
	public void onClientTick(TickEvent.ClientTickEvent event) {
		if (event.phase != TickEvent.Phase.END) {
			return;
		}
		Minecraft mc = Minecraft.getMinecraft();
		if (mc == null || mc.thePlayer == null) {
			return;
		}

		pollSpotifyBackgroundIfDue(System.currentTimeMillis());

		// GTA-style movement & Hold-to-Open while MineRadioScreen is open
		if (mc.currentScreen instanceof MineRadioScreen) {
			MineRadioScreen screen = (MineRadioScreen) mc.currentScreen;
			if (!screen.isTypingInTextBox()) {
				syncMovementKey(mc.gameSettings.keyBindForward);
				syncMovementKey(mc.gameSettings.keyBindBack);
				syncMovementKey(mc.gameSettings.keyBindLeft);
				syncMovementKey(mc.gameSettings.keyBindRight);
				syncMovementKey(mc.gameSettings.keyBindJump);
				syncMovementKey(mc.gameSettings.keyBindSprint);
				syncMovementKey(mc.gameSettings.keyBindSneak);

				if (config.holdToOpen && !screen.isInDrawer() && !isOpenRadioKeyPhysicallyDown()) {
					mc.displayGuiScreen(null);
				}
			} else {
				releaseMovementKeys(mc);
			}
		} else {
			if (config.holdToOpen) {
				if (isOpenRadioKeyPhysicallyDown() && mc.currentScreen == null) {
					openHud(mc);
				}
			} else {
				while (openRadioKey.isPressed()) {
					if (mc.currentScreen == null) {
						openHud(mc);
					}
				}
			}
		}

		while (toggleRadioKey.isPressed()) {
			boolean playing = audioEngine.isPlayingOrConnecting()
					|| (!audioEngine.isLiveRadioStreaming() && spotifyProvider.isSpotifyPlaying());
			if (playing) {
				stopAllAudio();
			} else if ((sessionState.activeMode == MineRadioScreen.RailMode.SPOTIFY
					|| "SPOTIFY".equals(audioEngine.getCurrentSourceTag()))
					&& spotifyProvider.isAnySpotifyAvailable(config)) {
				if (audioEngine.isLiveRadioStreaming()) {
					audioEngine.stop();
				}
				markSpotifyAction();
				spotifyProvider.resumeAsync(config).thenRunAsync(() -> {
					try {
						Thread.sleep(320);
					} catch (InterruptedException ignored) {
					}
					SpotifyProvider.NowPlaying np = spotifyProvider.fetchCurrentlyPlayingAsync(config).join();
					syncSpotifyFromNowPlaying(np);
				});
			} else {
				List<RadioStation> all = config.getAllStations();
				if (!all.isEmpty()) {
					int idx = Math.floorMod(config.lastStationIndex, all.size());
					playLiveStationExclusive(all.get(idx), "LIVE RADIO");
				}
			}
		}

		while (nextStationKey.isPressed()) {
			cycleQuickStation(1);
		}
		while (prevStationKey.isPressed()) {
			cycleQuickStation(-1);
		}
		while (volUpKey.isPressed()) {
			adjustQuickVolume(0.05F, 5);
		}
		while (volDownKey.isPressed()) {
			adjustQuickVolume(-0.05F, -5);
		}

		// Mute vanilla background music while radio or Spotify is playing.
		boolean shouldDuck = config.duckVanillaMusic && audioEngine.isPlayingOrConnecting();
		if (shouldDuck && !musicDucked) {
			float cur = mc.gameSettings.getSoundLevel(SoundCategory.MUSIC);
			if (cur > 0.0F) {
				savedVanillaMusicVol = cur;
				mc.gameSettings.setSoundLevel(SoundCategory.MUSIC, 0.0F);
				musicDucked = true;
			}
		} else if (!shouldDuck && musicDucked) {
			if (savedVanillaMusicVol >= 0.0F) {
				mc.gameSettings.setSoundLevel(SoundCategory.MUSIC, savedVanillaMusicVol);
			}
			savedVanillaMusicVol = -1.0F;
			musicDucked = false;
		}
	}

	private static void cycleQuickStation(int delta) {
		boolean useSpotify = !audioEngine.isLiveRadioStreaming()
				&& ("SPOTIFY".equals(audioEngine.getCurrentSourceTag())
						|| sessionState.activeMode == MineRadioScreen.RailMode.SPOTIFY
						|| spotifyProvider.isSpotifyPlaying());
		if (useSpotify) {
			if (!spotifyProvider.isAnySpotifyAvailable(config)) {
				spotifyProvider.pollLocalSpotifyAsync().thenAccept(np -> {
					if (np != null) {
						quickCycleSpotifyTrack(delta);
					} else if (toastOverlay != null) {
						Minecraft mc = Minecraft.getMinecraft();
						if (mc != null) {
							mc.addScheduledTask(() -> toastOverlay.show("SPOTIFY", "NOT DETECTED", "Open Spotify Desktop & play a song", 0xFF1DB954));
						}
					}
				});
				return;
			}
			quickCycleSpotifyTrack(delta);
			return;
		}
		List<RadioStation> all = config.getAllStations();
		if (all.isEmpty()) {
			return;
		}
		int idx = Math.floorMod(config.lastStationIndex + delta, all.size());
		config.lastStationIndex = idx;
		config.save();
		playLiveStationExclusive(all.get(idx), "LIVE RADIO");
	}

	private static void quickCycleSpotifyTrack(int delta) {
		final String prevTitle = audioEngine.getCurrentTitle();
		if (audioEngine.isLiveRadioStreaming()) {
			audioEngine.stop();
		}
		markSpotifyAction();
		java.util.concurrent.CompletableFuture<Boolean> action = delta > 0
				? spotifyProvider.nextTrackAsync(config)
				: spotifyProvider.previousTrackAsync(config);
		action.thenRunAsync(() -> {
			SpotifyProvider.NowPlaying np = null;
			int[] delays = { 260, 300, 320, 350, 380, 400 };
			for (int delay : delays) {
				try {
					Thread.sleep(delay);
				} catch (InterruptedException ignored) {
					break;
				}
				np = spotifyProvider.fetchCurrentlyPlayingAsync(config).join();
				if (np != null
						&& (prevTitle == null || prevTitle.trim().isEmpty() || !np.title().equalsIgnoreCase(prevTitle))) {
					break;
				}
			}
			if (np != null && !audioEngine.isLiveRadioStreaming()) {
				final String header = resolveSpotifyHeader(np);
				final SpotifyProvider.NowPlaying finalNp = np;
				audioEngine.setExternalNowPlaying(header, np.title(), np.artist(), "SPOTIFY", 0xFF1DB954, np.imageUrl());
				Minecraft mc = Minecraft.getMinecraft();
				if (mc != null && toastOverlay != null) {
					mc.addScheduledTask(() -> toastOverlay.show(header, finalNp.title(), finalNp.artist(), 0xFF1DB954, finalNp.imageUrl()));
				}
			}
		});
	}

	private static void adjustQuickVolume(float radioDelta, int spotifyDelta) {
		if ("SPOTIFY".equals(audioEngine.getCurrentSourceTag()) && spotifyProvider.isAnySpotifyAvailable(config)) {
			int next = Math.max(0, Math.min(100, spotifyProvider.getDeviceVolumePercent() + spotifyDelta));
			spotifyProvider.setVolumePercentAsync(config, next);
		} else {
			config.volume = Math.max(0.0F, Math.min(1.0F, Math.round((config.volume + radioDelta) * 100.0F) / 100.0F));
			config.save();
			audioEngine.setVolume(config.volume);
		}
	}

	private static void syncMovementKey(KeyBinding kb) {
		int code = kb.getKeyCode();
		if (code > 0) {
			KeyBinding.setKeyBindState(code, Keyboard.isKeyDown(code));
		}
	}

	private static void releaseMovementKeys(Minecraft mc) {
		KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), false);
		KeyBinding.setKeyBindState(mc.gameSettings.keyBindBack.getKeyCode(), false);
		KeyBinding.setKeyBindState(mc.gameSettings.keyBindLeft.getKeyCode(), false);
		KeyBinding.setKeyBindState(mc.gameSettings.keyBindRight.getKeyCode(), false);
		KeyBinding.setKeyBindState(mc.gameSettings.keyBindJump.getKeyCode(), false);
		KeyBinding.setKeyBindState(mc.gameSettings.keyBindSprint.getKeyCode(), false);
		KeyBinding.setKeyBindState(mc.gameSettings.keyBindSneak.getKeyCode(), false);
	}
}
