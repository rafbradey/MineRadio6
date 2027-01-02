package com.mineradio6.ui;

import com.mineradio6.MineRadio6Client;
import com.mineradio6.audio.RadioAudioEngine;
import com.mineradio6.config.MineRadioConfig;
import com.mineradio6.config.RadioStation;
import com.mineradio6.provider.RadioBrowserProvider;
import com.mineradio6.provider.SpotifyProvider;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.Util;
import net.minecraft.world.entity.Entity;

/**
 * Live Radio HUD screen.
 * Top 5-tile carousel reflects the active mode:
 *   - RADIO: default stations and pinned favorites
 *   - FAVORITES: pinned favorites (falls back to default stations when empty)
 *   - DISCOVER: live Radio Browser results with country flags and tooltips
 */
public final class MineRadioScreen extends Screen {
	public enum RailMode {
		RADIO("RADIO"),
		FAVORITES("FAVORITES"),
		DISCOVER("DISCOVER"),
		SPOTIFY("SPOTIFY");

		final String label;

		RailMode(String label) {
			this.label = label;
		}
	}

	private enum SubDrawer {
		NONE,
		SETTINGS,
		ADD_STREAM
	}

	private enum ScrollTarget {
		NONE,
		DISCOVER,
		FAVORITES,
		SPOTIFY
	}

	private static final class ClickZone {
		int x, y, w, h;
		Runnable action;

		void set(int x, int y, int w, int h, Runnable action) {
			this.x = x;
			this.y = y;
			this.w = w;
			this.h = h;
			this.action = action;
		}

		boolean contains(double mx, double my) {
			return mx >= x && mx < x + w && my >= y && my < y + h;
		}
	}

	private record CarouselItem(
			RadioStation station,
			String countryCode,
			String countryName,
			String artworkUrl,
			int sourceIndex
	) {
	}

	private static final String[][] GENRE_CHIPS = {
			{ "Lo-Fi", "lofi" },
			{ "Hip-Hop", "hiphop" },
			{ "Synth", "synthwave" },
			{ "Pop", "pop" },
			{ "Jazz", "jazz" },
			{ "Rock", "rock" },
			{ "Anime", "anime" }
	};

	private final MineRadioConfig config;
	private final RadioAudioEngine audio;
	private final RadioBrowserProvider radioBrowser;
	private SpotifyProvider spotify;
	private final MineRadio6Client.SessionState session;

	private RailMode activeMode;
	private SubDrawer activeDrawer = SubDrawer.NONE;

	private int selectedRadioIdx;
	private int selectedFavoriteIdx;
	private int selectedDiscoverIdx;
	private int selectedSpotifyIdx;

	private List<RadioBrowserProvider.DiscoveredStation> discoveredStations;
	private List<SpotifyProvider.SpotifyPlaylist> spotifyPlaylists;
	private String activeGenreChip;
	private long libraryRevision;
	private long searchRevision;
	private boolean loadingPlaylists;
	private RadioLayout layout;
	private final List<CarouselItem> carousel = new ArrayList<>();
	private RailMode cachedMode;
	private Object cachedSource;
	private int cachedCount;
	private final Map<String, Integer> textWidths = new HashMap<>();
	private final Map<String, String> upperText = new HashMap<>();
	private final Map<String, FittedText> fittedText = new HashMap<>();
	private record FittedText(int width, String text) {}
	private List<SpotifyProvider.SpotifyTrack> renderedTracks;
	private String[] trackLabels;
	private String[] durations;
	private Runnable[] trackActions;
	private String loadingText = "";
	private String pausedArtist = "";
	private String pausedLabel = "";
	private SpotifyProvider.SpotifyPlaylist headerPlaylist;
	private String playlistHeader = "SPOTIFY";
	private long nextLabelUpdate;
	private String biome = "";
	private String transport = "";
	private static final RailMode[] MODES = RailMode.values();
	private static final String[] PERCENTAGES = new String[101];

	static {
		for (int i = 0; i <= 100; i++) {
			PERCENTAGES[i] = i + "%";
		}
	}
	private String loadingSpotifyPlaylistId = "";
	private double spotifyTrackScroll = 0.0;
	private double spotifyTrackMaxScroll = 0.0;
	private int spotifyListX = 0;
	private int spotifyListY = 0;
	private int spotifyListW = 0;
	private int spotifyListH = 0;
	private int spotifyTrackTop = 0;
	private int spotifyTrackViewportH = 0;
	private int spotifyThumbH = 18;

	private double discoverScroll = 0.0;
	private double discoverMaxScroll = 0.0;
	private int discoverListX = 0;
	private int discoverListY = 0;
	private int discoverListW = 0;
	private int discoverListH = 0;
	private int discoverTrackTop = 0;
	private int discoverTrackViewportH = 0;
	private int discoverThumbH = 18;

	private double favoritesScroll = 0.0;
	private double favoritesMaxScroll = 0.0;
	private int favoritesListX = 0;
	private int favoritesListY = 0;
	private int favoritesListW = 0;
	private int favoritesListH = 0;
	private int favoritesTrackTop = 0;
	private int favoritesTrackViewportH = 0;
	private int favoritesThumbH = 18;

	private ScrollTarget draggingScroll = ScrollTarget.NONE;
	private double clickY = 0.0;

	// Active volume track bounds for smooth click-and-drag support
	private int activeVolTrackX = 0;
	private int activeVolTrackY = 0;
	private int activeVolTrackW = 0;
	private boolean activeVolIsSpotify = false;
	private boolean draggingVolume = false;
	private long lastDragSpotifySendMs = 0L;

	private String subtleStatus = "";
	private int subtleStatusColor = 0xFFB8C0CF;
	private boolean busyLoading = false;
	private boolean invalidStreamUrl;

	// Deferred hover tooltip rendered cleanly on top of everything
	private String pendingTooltip = null;
	private int tooltipX = 0;
	private int tooltipY = 0;

	private EditBox primaryInput;
	private EditBox secondaryInput;
	private boolean textInputActivated = false;
	private boolean revealSpotifyId = false;

	private final long openedAtMs = System.currentTimeMillis();
	private boolean openKeyReleasedSinceOpen = false;

	// Stable buttons reuse their actions as well as their hit boxes.
	private final Runnable previous = () -> stepActiveCarousel(-1);
	private final Runnable next = () -> stepActiveCarousel(1);
	private final Runnable skipPrevious = () -> skipSpotify(-1);
	private final Runnable skipNext = () -> skipSpotify(1);
	private final Runnable playPause = this::clickSpotifyPower;
	private final Runnable settings = () -> {
		playClick();
		setDrawer(this.activeDrawer == SubDrawer.SETTINGS ? SubDrawer.NONE : SubDrawer.SETTINGS);
	};
	private final Runnable refresh = () -> {
		playClick();
		refreshSpotifyBridge();
	};
	private final Runnable power = () -> {
		playClick();
		List<CarouselItem> items = getActiveCarouselItems();
		togglePower(items, getActiveCarouselIndex(items.size()));
	};
	private final Runnable quieter = () -> adjustActiveVolume(-1);
	private final Runnable louder = () -> adjustActiveVolume(1);
	private double clickX;
	private final Runnable startDrag = () -> {
		applyVolumeFromMouseX(this.clickX, this.activeVolIsSpotify, true);
		this.draggingVolume = true;
		playClick();
	};
	private final Runnable[] modeActions = new Runnable[MODES.length];
	private final List<Runnable> tileActions = new ArrayList<>();
	private final List<ClickZone> clickZones = new ArrayList<>();
	private int zoneCount;

	private void zone(int x, int y, int w, int h, Runnable action) {
		if (this.zoneCount == this.clickZones.size()) {
			this.clickZones.add(new ClickZone());
		}
		this.clickZones.get(this.zoneCount++).set(x, y, w, h, action);
	}

	public MineRadioScreen(
			MineRadioConfig config,
			RadioAudioEngine audio,
			RadioBrowserProvider radioBrowser,
			SpotifyProvider spotify
	) {
		super(Component.literal("MineRadio 6"));
		this.config = config;
		this.audio = audio;
		this.radioBrowser = radioBrowser;
		this.spotify = spotify;
		this.session = MineRadio6Client.getSessionState();
		for (RailMode mode : MODES) {
			this.modeActions[mode.ordinal()] = () -> switchMode(mode);
		}
		this.activeMode = this.session.activeMode;
		this.selectedRadioIdx = config.lastStationIndex;
		this.selectedFavoriteIdx = this.session.selectedFavoriteIdx;
		this.selectedDiscoverIdx = this.session.selectedDiscoverIdx;
		this.selectedSpotifyIdx = this.session.selectedSpotifyIdx;
		this.discoveredStations = this.session.discoveredStations;
		this.spotifyPlaylists = this.session.spotifyPlaylists;
		this.activeGenreChip = this.session.activeGenreChip;
	}

	private void saveSessionState() {
		this.session.activeMode = this.activeMode;
		this.session.selectedFavoriteIdx = this.selectedFavoriteIdx;
		this.session.selectedDiscoverIdx = this.selectedDiscoverIdx;
		this.session.selectedSpotifyIdx = this.selectedSpotifyIdx;
		this.session.discoveredStations = this.discoveredStations;
		this.session.spotifyPlaylists = this.spotifyPlaylists;
		this.session.activeGenreChip = this.activeGenreChip;
		if (this.activeMode == RailMode.DISCOVER && this.activeDrawer == SubDrawer.NONE && this.primaryInput != null) {
			this.session.lastSearchQuery = this.primaryInput.getValue();
		}
	}

	@Override
	public void removed() {
		applySettings();
		saveSessionState();
		MineRadio6Client.onRadioScreenClosed(this.minecraft);
		super.removed();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	public boolean isTypingInTextBox() {
		return this.textInputActivated
				&& ((this.primaryInput != null && this.primaryInput.isFocused())
						|| (this.secondaryInput != null && this.secondaryInput.isFocused()));
	}

	public boolean isInDrawer() {
		return this.activeDrawer != SubDrawer.NONE;
	}

	private void deactivateTextInputs() {
		this.textInputActivated = false;
		if (this.primaryInput != null) {
			this.primaryInput.setFocused(false);
			this.primaryInput.setEditable(false);
		}
		if (this.secondaryInput != null) {
			this.secondaryInput.setFocused(false);
			this.secondaryInput.setEditable(false);
		}
		this.setFocused(null);
	}

	private void activateTextInput(EditBox target) {
		this.textInputActivated = true;
		if (this.primaryInput != null) {
			boolean match = this.primaryInput == target;
			this.primaryInput.setEditable(match);
			this.primaryInput.setFocused(match);
		}
		if (this.secondaryInput != null) {
			boolean match = this.secondaryInput == target;
			this.secondaryInput.setEditable(match);
			this.secondaryInput.setFocused(match);
		}
		this.setFocused(target);
	}

	private float getUiScale() {
		return this.layout.scale();
	}

	private int vw() {
		return this.layout.width();
	}

	private int vh() {
		return this.layout.height();
	}

	private boolean isCompactHeight() {
		return this.layout.compact();
	}

	private int getTopY() {
		return this.layout.top();
	}

	private int getActiveTileSize() {
		return this.layout.tileSize();
	}

	private int getSideTileSize() {
		if (vw() < 460) {
			return 40;
		}
		if (vw() < 560) {
			return 46;
		}
		return 54;
	}

	private int getTileGap() {
		return vw() < 560 ? 5 : 8;
	}

	private int getMaxVisibleSlots(int count) {
		if (vw() < 500) {
			return count >= 3 ? 1 : 0;
		}
		return count >= 5 ? 2 : (count >= 3 ? 1 : 0);
	}

	private int getSideAnchorOffset(int count) {
		int slots = getMaxVisibleSlots(count);
		int halfW = getActiveTileSize() / 2 + slots * (getSideTileSize() + getTileGap());
		int desired = Math.max(108, halfW + 22);
		int maxSafe = Math.max(104, vw() / 2 - 64);
		return Math.min(desired, maxSafe);
	}

	private int getNowPlayingY() {
		return this.layout.nowPlayingY();
	}

	private int getVolumeY() {
		return this.layout.volumeY();
	}

	private int getPanelY() {
		return getVolumeY() + (isCompactHeight() ? 16 : 20);
	}

	private int getDiscoverSearchY() {
		return getPanelY() + 22;
	}

	private int getDiscoverListY() {
		return getDiscoverSearchY() + 22;
	}

	private int getSettingsDrawerH() {
		return isCompactHeight() ? 176 : 208;
	}

	private int getSettingsInputOffsetY() {
		return isCompactHeight() ? 132 : 158;
	}

	private boolean hasBottomPanelOpen() {
		if (this.activeDrawer != SubDrawer.NONE) {
			return true;
		}
		if (this.activeMode == RailMode.FAVORITES || this.activeMode == RailMode.DISCOVER) {
			return true;
		}
		return this.activeMode == RailMode.SPOTIFY && this.spotify.isConnected(this.config);
	}

	private boolean shouldShowBottomRightCard() {
		return this.layout.showCard(hasBottomPanelOpen(), this.activeMode == RailMode.SPOTIFY);
	}

	private void rebuildInputWidgets() {
		this.zoneCount = 0;
		for (ClickZone zone : this.clickZones) {
			zone.action = null;
		}
		this.draggingVolume = false;
		clearWidgets();
		this.primaryInput = null;
		this.secondaryInput = null;
		this.textInputActivated = false;

		if (this.activeDrawer == SubDrawer.ADD_STREAM) {
			int pw = Math.min(340, vw() - 28);
			int px = (vw() - pw) / 2;
			int py = getAddStreamDrawerY();
			int w = pw - 28;
			this.primaryInput = new EditBox(this.font, px + 14, py + 36, w, 18, Component.literal("Station Name"));
			this.primaryInput.setMaxLength(36);
			this.primaryInput.setHint(Component.literal("e.g. MY LO-FI FM"));
			addRenderableWidget(this.primaryInput);

			this.secondaryInput = new EditBox(this.font, px + 14, py + 72, w, 18, Component.literal("MP3 Stream URL"));
			this.secondaryInput.setMaxLength(256);
			this.secondaryInput.setHint(Component.literal("https://... (Icecast / MP3 URL)"));
			addRenderableWidget(this.secondaryInput);
			activateTextInput(this.primaryInput);
		} else if (this.activeDrawer == SubDrawer.SETTINGS) {
			int pw = Math.min(340, vw() - 28);
			int px = (vw() - pw) / 2;
			int py = getSettingsDrawerY();
			int w = pw - 28 - 44; // Reserve right-side space for visibility toggle and remove buttons
			this.revealSpotifyId = false;
			this.primaryInput = new EditBox(this.font, px + 14, py + getSettingsInputOffsetY(), w, 18, Component.literal("Spotify Client ID"));
			this.primaryInput.setMaxLength(80);
			this.primaryInput.setValue(this.config.spotifyClientId);
			this.primaryInput.setHint(Component.literal("Click to enter optional Spotify Client ID"));
			this.primaryInput.setFormatter((str, displayPos) -> {
				String shown = this.revealSpotifyId ? str : "*".repeat(str.length());
				return FormattedCharSequence.forward(shown, Style.EMPTY);
			});
			this.primaryInput.setEditable(false);
			this.primaryInput.setFocused(false);
			addRenderableWidget(this.primaryInput);
		} else if (this.activeMode == RailMode.DISCOVER) {
			int pw = Math.min(360, vw() - 32);
			int px = (vw() - pw) / 2;
			this.primaryInput = new EditBox(this.font, px + 8, getDiscoverSearchY(), pw - 70, 18, Component.literal("Search Radio"));
			this.primaryInput.setMaxLength(80);
			this.primaryInput.setValue(this.session.lastSearchQuery != null ? this.session.lastSearchQuery : "");
			this.primaryInput.setHint(Component.literal("Click here to search 40,000+ live stations..."));
			this.primaryInput.setEditable(false);
			this.primaryInput.setFocused(false);
			addRenderableWidget(this.primaryInput);
		}
	}

	@Override
	protected void init() {
		super.init();
		this.layout = RadioLayout.fit(this.width, this.height, this.minecraft.getWindow().getGuiScale());
		this.textWidths.clear();
		this.fittedText.clear();
		this.nextLabelUpdate = 0;
		MineRadio6Client.activateSlowMo(this.minecraft);
		String primary = this.primaryInput == null ? null : this.primaryInput.getValue();
		String secondary = this.secondaryInput == null ? null : this.secondaryInput.getValue();
		rebuildInputWidgets();
		if (primary != null && this.primaryInput != null) {
			this.primaryInput.setValue(primary);
		}
		if (secondary != null && this.secondaryInput != null) {
			this.secondaryInput.setValue(secondary);
		}
		loadMode();
	}

	private void loadMode() {
		if (this.activeMode == RailMode.DISCOVER && this.discoveredStations.isEmpty() && !this.busyLoading) {
			runDiscoverTag("lofi");
		} else if (this.activeMode == RailMode.SPOTIFY) {
			MineRadio6Client.requestSpotifyPoll();
			if (this.spotify.isConnected(this.config)) {
				if (this.spotifyPlaylists.isEmpty() && !this.loadingPlaylists) {
					refreshSpotifyPlaylists();
				} else {
					ensureSelectedSpotifyTracksLoaded();
				}
			}
		}
	}

	private void switchMode(RailMode mode) {
		playClick();
		saveSessionState();
		applySettings();
		this.activeDrawer = SubDrawer.NONE;
		this.activeMode = mode;
		this.subtleStatus = "";
		rebuildInputWidgets();
		saveSessionState();
		loadMode();
	}

	public void spotifyLoginExpired() {
		resetLibrary();
		this.subtleStatus = "Spotify login expired. Reconnect in Settings.";
		this.subtleStatusColor = 0xFFF0B84C;
	}

	public void spotifyLoggedIn() {
		resetLibrary();
		this.subtleStatus = "Connected to Spotify";
		this.subtleStatusColor = 0xFF4ADE62;
		refreshSpotifyPlaylists();
	}

	private void resetLibrary() {
		this.libraryRevision++;
		this.loadingPlaylists = false;
		this.loadingSpotifyPlaylistId = "";
		this.spotifyPlaylists = List.of();
		this.selectedSpotifyIdx = 0;
		this.spotifyTrackScroll = 0;
		this.spotifyTrackMaxScroll = 0;
		this.cachedMode = null;
		this.renderedTracks = null;
		this.headerPlaylist = null;
		this.playlistHeader = "SPOTIFY";
		this.trackLabels = this.durations = null;
		this.trackActions = null;
	}

	private boolean currentLibrary(long revision) {
		return this.minecraft.screen == this && this.libraryRevision == revision && this.spotify.isConnected(this.config);
	}

	private void refreshSpotifyPlaylists() {
		long revision = ++this.libraryRevision;
		this.loadingPlaylists = true;
		this.loadingSpotifyPlaylistId = "";
		this.spotify.fetchPlaylistsAsync(this.config).thenAcceptAsync(list -> {
			if (!currentLibrary(revision)) {
				return;
			}
			this.loadingPlaylists = false;
			this.spotifyPlaylists = list;
			saveSessionState();
			ensureSelectedSpotifyTracksLoaded();
		}, this.minecraft);
	}

	private void ensureSelectedSpotifyTracksLoaded() {
		if (!this.spotify.isConnected(this.config) || this.spotifyPlaylists.isEmpty() || this.loadingPlaylists) {
			return;
		}
		int idx = Math.floorMod(this.selectedSpotifyIdx, this.spotifyPlaylists.size());
		SpotifyProvider.SpotifyPlaylist pl = this.spotifyPlaylists.get(idx);
		if (pl.id().isBlank() || this.session.spotifyTracksCache.containsKey(pl.id())
				|| pl.id().equals(this.loadingSpotifyPlaylistId)) {
			return;
		}
		long revision = this.libraryRevision;
		this.loadingSpotifyPlaylistId = pl.id();
		this.spotify.fetchPlaylistTracksAsync(this.config, pl.id()).thenAcceptAsync(tracks -> {
			if (currentLibrary(revision)) {
				this.session.spotifyTracksCache.put(pl.id(), tracks);
				if (pl.id().equals(this.loadingSpotifyPlaylistId)) {
					this.loadingSpotifyPlaylistId = "";
				}
			}
		}, this.minecraft);
	}

	private void refreshSpotifyBridge() {
		this.subtleStatus = "Refreshing Spotify...";
		this.subtleStatusColor = 0xFF1DB954;
		MineRadio6Client.refreshSpotify(snapshot -> {
			if (this.minecraft.screen != this || this.activeMode != RailMode.SPOTIFY) {
				return;
			}
			if (snapshot != null && snapshot.track() != null) {
				this.subtleStatus = snapshot.track().playing() ? "Spotify synced" : "Spotify detected (paused)";
				this.subtleStatusColor = 0xFF4ADE62;
			} else {
				this.subtleStatus = snapshot == null ? this.spotify.getStatusMessage() : "Open Spotify Desktop & play a song";
				this.subtleStatusColor = 0xFFF0B84C;
			}
		});
	}

	private void applySettings() {
		if (this.activeDrawer != SubDrawer.SETTINGS || this.primaryInput == null) {
			return;
		}
		String id = this.primaryInput.getValue().trim();
		if (!id.equals(this.config.spotifyClientId) || (id.isBlank() && !this.config.spotifyRefreshToken.isBlank())) {
			changeClientId(id);
		}
	}

	private void changeClientId(String id) {
		this.spotify = MineRadio6Client.changeSpotifyClientId(id);
		resetLibrary();
		this.revealSpotifyId = false;
		this.primaryInput.setValue(id);
		if (id.isBlank()) {
			refreshSpotifyBridge();
		} else {
			this.subtleStatus = "Click Connect Spotify to sign in";
			this.subtleStatusColor = 0xFFF0B84C;
		}
	}

	private void setDrawer(SubDrawer next) {
		this.invalidStreamUrl = false;
		saveSessionState();
		applySettings();
		this.activeDrawer = next;
		rebuildInputWidgets();
	}

	private List<CarouselItem> getActiveCarouselItems() {
		Object source = switch (this.activeMode) {
			case SPOTIFY -> this.spotify.isConnected(this.config) ? this.spotifyPlaylists : this.spotify.getLastNowPlaying();
			case DISCOVER -> this.discoveredStations;
			default -> this.config.customStations;
		};
		int count = source instanceof List<?> list ? list.size() : 0;
		if (this.cachedMode == this.activeMode && this.cachedSource == source && this.cachedCount == count) {
			return this.carousel;
		}
		this.cachedMode = this.activeMode;
		this.cachedSource = source;
		this.cachedCount = count;
		List<CarouselItem> items = this.carousel;
		items.clear();
		if (this.activeMode == RailMode.SPOTIFY) {
			if (!this.spotifyPlaylists.isEmpty()) {
				for (int i = 0; i < this.spotifyPlaylists.size(); i++) {
					SpotifyProvider.SpotifyPlaylist pl = this.spotifyPlaylists.get(i);
					items.add(new CarouselItem(pl.toWheelTile(), "", "", pl.imageUrl(), i));
				}
			} else if (!this.spotify.isConnected(this.config) && this.spotify.isLocalSpotifyDetected()) {
				SpotifyProvider.NowPlaying np = this.spotify.getLastNowPlaying();
				String title = np != null && !np.title().isBlank() ? np.title() : "SPOTIFY DESKTOP";
				String art = np != null ? np.imageUrl() : "";
				RadioStation localTile = new RadioStation(
						"sp_local_free",
						"SPOTIFY",
						title,
						"SPOTIFY",
						"PC",
						"",
						0xFF1DB954,
						0xFF0D3B20,
						0xFF9BF0B5
				);
				items.add(new CarouselItem(localTile, "", "", art, 0));
			}
			return items;
		}
		if (this.activeMode == RailMode.DISCOVER) {
			for (int i = 0; i < this.discoveredStations.size(); i++) {
				RadioBrowserProvider.DiscoveredStation d = this.discoveredStations.get(i);
				items.add(new CarouselItem(d.toRadioStation(), d.countryCode(), d.countryName(), d.safeImageUrl(), i));
			}
			return items;
		}
		if (this.activeMode == RailMode.FAVORITES) {
			for (int i = 0; i < this.config.customStations.size(); i++) {
				RadioStation st = this.config.customStations.get(i);
				items.add(new CarouselItem(st, "", "", st.safeImageUrl(), i));
			}
			return items;
		}
		List<RadioStation> all = this.config.getAllStations();
		for (int i = 0; i < all.size(); i++) {
			RadioStation st = all.get(i);
			items.add(new CarouselItem(st, "", "", st.safeImageUrl(), i));
		}
		return items;
	}

	private int getActiveCarouselIndex(int size) {
		if (size <= 0) {
			return 0;
		}
		return switch (this.activeMode) {
			case SPOTIFY -> {
				this.selectedSpotifyIdx = Math.floorMod(this.selectedSpotifyIdx, size);
				yield this.selectedSpotifyIdx;
			}
			case DISCOVER -> {
				this.selectedDiscoverIdx = Math.floorMod(this.selectedDiscoverIdx, size);
				yield this.selectedDiscoverIdx;
			}
			case FAVORITES -> {
				this.selectedFavoriteIdx = Math.floorMod(this.selectedFavoriteIdx, size);
				yield this.selectedFavoriteIdx;
			}
			case RADIO -> {
				this.selectedRadioIdx = Math.floorMod(this.selectedRadioIdx, size);
				yield this.selectedRadioIdx;
			}
		};
	}

	private void selectAndPlayActiveCarousel(int idx) {
		List<CarouselItem> items = getActiveCarouselItems();
		if (items.isEmpty()) {
			return;
		}
		int wrapped = Math.floorMod(idx, items.size());
		CarouselItem chosen = items.get(wrapped);
		playClick();

		if (this.activeMode == RailMode.SPOTIFY) {
			this.selectedSpotifyIdx = wrapped;
			this.spotifyTrackScroll = 0.0;
			ensureSelectedSpotifyTracksLoaded();
			if (wrapped < this.spotifyPlaylists.size()) {
				playSpotifyContext(this.spotifyPlaylists.get(wrapped), null);
			} else if (this.spotify.isLocalSpotifyDetected()) {
				toggleSpotify();
			}
		} else if (this.activeMode == RailMode.DISCOVER) {
			this.selectedDiscoverIdx = wrapped;
			ensureDiscoverSelectionVisible();
			MineRadio6Client.playLiveStationExclusive(chosen.station(), "DISCOVER");
			this.subtleStatus = "Tuning into " + chosen.station().name() + "...";
			this.subtleStatusColor = 0xFF66E4FF;
		} else if (this.activeMode == RailMode.FAVORITES) {
			this.selectedFavoriteIdx = wrapped;
			ensureFavoritesSelectionVisible();
			MineRadio6Client.playLiveStationExclusive(chosen.station(), "FAVORITES");
		} else {
			this.selectedRadioIdx = wrapped;
			this.config.lastStationIndex = wrapped;
			this.config.save();
			MineRadio6Client.playLiveStationExclusive(chosen.station(), "LIVE RADIO");
		}
		saveSessionState();
	}

	private void skipSpotify(int delta) {
		playClick();
		this.subtleStatus = "";
		MineRadio6Client.quickCycleSpotifyTrack(delta);
	}

	private void clickSpotifyPower() {
		playClick();
		toggleSpotify();
	}

	private void toggleSpotify() {
		this.subtleStatus = "";
		MineRadio6Client.setSpotifyPlaying(!MineRadio6Client.spotifyPlaying());
	}

	private void stepActiveCarousel(int delta) {
		if (this.activeMode == RailMode.SPOTIFY && this.spotifyPlaylists.isEmpty()) {
			skipSpotify(delta);
			return;
		}
		List<CarouselItem> items = getActiveCarouselItems();
		if (items.isEmpty()) {
			return;
		}
		int cur = getActiveCarouselIndex(items.size());
		selectAndPlayActiveCarousel(cur + delta);
	}

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		if (this.minecraft != null && this.minecraft.level != null) {
			this.renderBlurredBackground(partialTick);
		}
		graphics.fillGradient(0, 0, this.width, this.height / 2 + 24, 0xB406080C, 0x3606080C);
		graphics.fillGradient(0, this.height / 2 + 24, this.width, this.height, 0x3606080C, 0x8A06080C);
	}

	@Override
	public void render(GuiGraphics g, int rawMouseX, int rawMouseY, float partialTick) {
		if (!this.openKeyReleasedSinceOpen && !MineRadio6Client.isOpenRadioKeyPhysicallyDown()) {
			this.openKeyReleasedSinceOpen = true;
		}
		this.renderBackground(g, rawMouseX, rawMouseY, partialTick);
		float uiScale = getUiScale();
		g.pose().pushPose();
		if (uiScale != 1.0F) {
			g.pose().scale(uiScale, uiScale, 1.0F);
		}
		try {
			this.zoneCount = 0;
			this.pendingTooltip = null;
			int mouseX = Math.round(rawMouseX / uiScale);
			int mouseY = Math.round(rawMouseY / uiScale);
			int centerX = vw() / 2;
			int topY = getTopY();

			List<CarouselItem> carouselItems = getActiveCarouselItems();
			int activeIdx = getActiveCarouselIndex(carouselItems.size());

			int drawerTop = switch (this.activeDrawer) {
				case SETTINGS -> getSettingsDrawerY();
				case ADD_STREAM -> getAddStreamDrawerY();
				case NONE -> vh();
			};
			if (drawerTop >= getNowPlayingY()) {
				int sideOffset = getSideAnchorOffset(carouselItems.size());
				renderTopCarousel(g, carouselItems, activeIdx, centerX, topY, mouseX, mouseY);
				renderLeftModeRail(g, centerX - sideOffset, topY + 2, mouseX, mouseY);
				renderRightControls(g, centerX + sideOffset, topY, mouseX, mouseY);
			}
			renderTopRightGear(g, mouseX, mouseY);
			if (drawerTop >= getVolumeY() - 2) {
				renderNowPlayingCenter(g, carouselItems, activeIdx, centerX, getNowPlayingY(), mouseX, mouseY);
			}

			int volY = getVolumeY();
			if (this.activeDrawer != SubDrawer.NONE) {
				renderCleanDrawer(g, mouseX, mouseY);
			} else if (this.activeMode == RailMode.RADIO) {
				renderMinimalVolumeStrip(g, centerX, volY, mouseX, mouseY);
			} else if (this.activeMode == RailMode.FAVORITES) {
				renderMinimalVolumeStrip(g, centerX, volY, mouseX, mouseY);
				renderCleanFavoritesList(g, mouseX, mouseY);
			} else if (this.activeMode == RailMode.DISCOVER) {
				renderMinimalVolumeStrip(g, centerX, volY, mouseX, mouseY);
				renderCleanDiscoverPanel(g, mouseX, mouseY);
			} else if (this.activeMode == RailMode.SPOTIFY) {
				renderCleanSpotifyPanel(g, centerX, mouseX, mouseY);
			}

			boolean showCard = shouldShowBottomRightCard();
			if (showCard) {
				renderBottomRightStatusCard(g);
			} else if (MineRadio6Client.isSlowMoActive()) {
				int sx = vw() - 56;
				int sy = vh() - (isCompactHeight() ? 18 : 22);
				g.fill(sx, sy, sx + 44, sy + 12, 0x880D1016);
				g.drawCenteredString(this.font, "SLO-MO", sx + 22, sy + 2, 0xFF66E4FF);
			}

			int hintMaxW = vw() - (!showCard && MineRadio6Client.isSlowMoActive() ? 80 : 28);
			String hint = trim("WASD Move  ·  Scroll / Q E  ·  ↑ ↓ Mode  ·  X Off  ·  R Close", hintMaxW);
			g.drawString(this.font, hint, 14, this.layout.hintY(), 0x58FFFFFF);

			// Render EditBox widgets directly to avoid duplicate background blur in 1.21.x
			if (this.primaryInput != null) {
				this.primaryInput.render(g, mouseX, mouseY, partialTick);
			}
			if (this.secondaryInput != null) {
				this.secondaryInput.render(g, mouseX, mouseY, partialTick);
			}

			// Render hover tooltip last so it draws above all other HUD layers
			if (this.pendingTooltip != null && !this.pendingTooltip.isBlank()) {
				renderHoverTooltip(g, this.pendingTooltip, this.tooltipX, this.tooltipY);
			}
		} finally {
			g.pose().popPose();
		}
	}

	private void renderTopRightGear(GuiGraphics g, int mouseX, int mouseY) {
		int size = 20;
		int gx = vw() - size - 14;
		int gy = 14;
		boolean active = this.activeDrawer == SubDrawer.SETTINGS;
		boolean hov = isHovered(mouseX, mouseY, gx, gy, size, size);
		g.fill(gx, gy, gx + size, gy + size, active ? 0xCCFFFFFF : (hov ? 0x66FFFFFF : 0x440D1016));
		g.drawCenteredString(this.font, "⚙", gx + size / 2, gy + 6, active ? 0xFF10131A : 0xE0FFFFFF);
		zone(gx, gy, size, size, this.settings);
	}

	private void renderLeftModeRail(GuiGraphics g, int rightAnchorX, int topY, int mouseX, int mouseY) {
		RailMode[] modes = MODES;
		int spacing = isCompactHeight() ? 14 : 17;
		int railX = rightAnchorX - 10;

		g.vLine(railX, topY + 6, topY + (modes.length - 1) * spacing + 6, 0x66D8DCE6);

		for (int i = 0; i < modes.length; i++) {
			RailMode mode = modes[i];
			int ny = topY + i * spacing;
			boolean active = this.activeMode == mode;
			int labelW = textWidth(mode.label);
			int hitX = railX - labelW - 18;
			int hitW = labelW + 26;
			boolean hovered = isHovered(mouseX, mouseY, hitX, ny - 2, hitW, 16);

			if (active) {
				g.fill(railX - 5, ny + 1, railX + 6, ny + 12, 0xFFFFFFFF);
				g.fill(railX - 3, ny + 3, railX + 4, ny + 10, 0xFF12161E);
				g.fill(railX - 1, ny + 5, railX + 2, ny + 8, 0xFFFFFFFF);
			} else {
				g.fill(railX - 2, ny + 4, railX + 3, ny + 9, hovered ? 0xFFFFFFFF : 0x99CFD6E0);
			}

			int textCol = active ? 0xFFFFFFFF : (hovered ? 0xFFE6ECF5 : 0x88AEB6C4);
			g.drawString(this.font, mode.label, railX - labelW - 11, ny + 3, textCol);

			zone(hitX, ny - 2, hitW, Math.min(spacing, 16), this.modeActions[i]);
		}
	}

	private void renderTopCarousel(
			GuiGraphics g,
			List<CarouselItem> items,
			int activeIdx,
			int centerX,
			int topY,
			int mouseX,
			int mouseY
	) {
		int count = items.size();
		if (count == 0) {
			int size = getActiveTileSize();
			int tileX = centerX - size / 2;
			g.fill(tileX, topY, tileX + size, topY + size, 0x660D1017);
			drawBorder(g, tileX, topY, size, size, this.activeMode == RailMode.SPOTIFY ? 0x881DB954 : 0x55FFFFFF);
			String topTxt;
			String botTxt;
			if (this.activeMode == RailMode.SPOTIFY) {
				topTxt = "SPOTIFY";
				botTxt = this.spotify.isConnected(this.config) ? "SYNCING" : "OPEN APP";
			} else if (this.activeMode == RailMode.FAVORITES) {
				topTxt = "NO";
				botTxt = "FAVORITES";
			} else {
				topTxt = this.busyLoading ? "LOADING" : "NO";
				botTxt = this.busyLoading ? "..." : "STATIONS";
			}
			g.drawCenteredString(this.font, topTxt, centerX, topY + size / 2 - 10, this.activeMode == RailMode.SPOTIFY ? 0xFF1DB954 : 0xAAB8C0CF);
			g.drawCenteredString(this.font, botTxt, centerX, topY + size / 2 + 2, 0x889AA4B8);
			return;
		}

		int sideSize = getSideTileSize();
		int activeSize = getActiveTileSize();
		int gap = getTileGap();
		int maxSlot = getMaxVisibleSlots(count);
		int arrowY = topY + (activeSize - 8) / 2;

		int leftArrowX = centerX - (activeSize / 2) - (sideSize + gap) * maxSlot - 14;
		boolean leftHov = isHovered(mouseX, mouseY, leftArrowX - 4, arrowY - 8, 16, 24);
		g.drawCenteredString(this.font, "<", leftArrowX + 4, arrowY, leftHov ? 0xFFFFFFFF : 0xA8D0D8E4);
		zone(leftArrowX - 4, arrowY - 8, 16, 24, this.previous);

		int rightArrowX = centerX + (activeSize / 2) + (sideSize + gap) * maxSlot + 6;
		boolean rightHov = isHovered(mouseX, mouseY, rightArrowX - 4, arrowY - 8, 16, 24);
		g.drawCenteredString(this.font, ">", rightArrowX + 4, arrowY, rightHov ? 0xFFFFFFFF : 0xA8D0D8E4);
		zone(rightArrowX - 4, arrowY - 8, 16, 24, this.next);
		for (int slot = -maxSlot; slot <= maxSlot; slot++) {
			int idx = Math.floorMod(activeIdx + slot, count);
			CarouselItem item = items.get(idx);
			boolean isCenter = slot == 0;
			int size = isCenter ? activeSize : sideSize;

			int tileX;
			if (slot == 0) {
				tileX = centerX - activeSize / 2;
			} else if (slot < 0) {
				tileX = centerX - activeSize / 2 - gap - sideSize + (slot + 1) * (sideSize + gap);
			} else {
				tileX = centerX + activeSize / 2 + gap + (slot - 1) * (sideSize + gap);
			}
			int tileY = topY + (activeSize - size) / 2;
			boolean hovered = isHovered(mouseX, mouseY, tileX, tileY, size, size);

			drawCarouselTile(g, item, tileX, tileY, size, isCenter, hovered, mouseX, mouseY);

			while (this.tileActions.size() <= idx) {
				int clickedIdx = this.tileActions.size();
				this.tileActions.add(() -> {
					if (isInDrawer()) {
						setDrawer(SubDrawer.NONE);
					}
					if (this.activeMode == RailMode.SPOTIFY
							&& clickedIdx == this.selectedSpotifyIdx
							&& (MineRadio6Client.spotifyPlaying() || this.spotify.getLastNowPlaying() != null)) {
						playClick();
						toggleSpotify();
						return;
					}
					selectAndPlayActiveCarousel(clickedIdx);
				});
			}
			zone(tileX, tileY, size, size, this.tileActions.get(idx));
		}
	}

	private void drawCarouselTile(
			GuiGraphics g,
			CarouselItem item,
			int x,
			int y,
			int size,
			boolean active,
			boolean hovered,
			int mouseX,
			int mouseY
	) {
		RadioStation station = item.station();
		if (active) {
			g.fill(x - 2, y + 3, x + size + 2, y + size + 4, 0x55000000);
		}
		boolean drewArt = this.config.showSpotifyCoverArt
				&& item.artworkUrl() != null
				&& !item.artworkUrl().isBlank()
				&& CoverArtCache.drawCover(g, item.artworkUrl(), x, y, size, 1.0F);

		if (drewArt) {
			// Subtle bottom scrim so active equalizer bars read cleanly over bright covers
			g.fillGradient(x, y + size - 18, x + size, y + size, 0x00000000, 0xAA000000);
			if (hovered && !active) {
				this.pendingTooltip = station.name();
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
		} else {
			g.fillGradient(x, y, x + size, y + size, station.colorTop(), station.colorBottom());
			g.fill(x + 3, y + size / 2 - 2, x + size - 3, y + size / 2 + 1, 0x28FFFFFF);
			g.fill(x + 4, y + 4, x + size - 4, y + 6, 0x3CFFFFFF);

			int midX = x + size / 2;
			int topTextY = y + size / 2 - 9;
			int botTextY = y + size / 2 + 3;

			g.drawCenteredString(this.font, station.badgeTop(), midX + 1, topTextY + 1, 0x88000000);
			g.drawCenteredString(this.font, station.badgeTop(), midX, topTextY, 0xFFFFFFFF);
			g.drawCenteredString(this.font, station.badgeBottom(), midX + 1, botTextY + 1, 0x88000000);
			g.drawCenteredString(this.font, station.badgeBottom(), midX, botTextY, station.accentColor());
		}

		// Draw country flag in top-right corner of Discover carousel tiles
		if (item.countryCode() != null && !item.countryCode().isBlank()) {
			int fx = x + size - PixelFlagRenderer.FLAG_W - 4;
			int fy = y + 5;
			PixelFlagRenderer.drawFlag(g, item.countryCode(), fx, fy);
			if (isHovered(mouseX, mouseY, fx - 1, fy - 1, PixelFlagRenderer.FLAG_W + 2, PixelFlagRenderer.FLAG_H + 2)) {
				this.pendingTooltip = PixelFlagRenderer.getFullCountryName(item.countryCode(), item.countryName());
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
		}

		if (active && this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.PLAYING
				&& (station.name().equalsIgnoreCase(this.audio.getCurrentStationName())
						|| (this.activeMode == RailMode.SPOTIFY && "SPOTIFY".equals(this.audio.getCurrentSourceTag())))) {
			long t = System.currentTimeMillis() / 110L;
			int startX = x + size / 2 - 12;
			int barCol = this.activeMode == RailMode.SPOTIFY ? 0xEE1DB954 : 0xDDFFFFFF;
			for (int i = 0; i < 5; i++) {
				int barH = 3 + (int) Math.abs(Math.sin(t * 0.7 + i * 1.3) * 7.0);
				int bx = startX + i * 5;
				g.fill(bx, y + size - 4 - barH, bx + 3, y + size - 4, barCol);
			}
		}

		if (!active && !hovered) {
			g.fill(x, y, x + size, y + size, 0x4607090E);
		}

		// Hover pause/play overlay on the active Spotify tile
		if (active && hovered
				&& this.activeMode == RailMode.SPOTIFY
				&& (this.spotify.isConnected(this.config) || this.spotify.isLocalSpotifyDetected())) {
			g.fill(x, y, x + size, y + size, 0x6606080C);
			int cx = x + size / 2;
			int cy = y + size / 2;
			g.fill(cx - 10, cy - 10, cx + 10, cy + 10, 0xCC0D1016);
			drawBorder(g, cx - 10, cy - 10, 20, 20, 0xCC1DB954);
			if (MineRadio6Client.spotifyPlaying()) {
				g.fill(cx - 4, cy - 5, cx - 1, cy + 5, 0xFFFFFFFF);
				g.fill(cx + 2, cy - 5, cx + 5, cy + 5, 0xFFFFFFFF);
			} else {
				for (int i = 0; i < 6; i++) {
					g.fill(cx - 3 + i, cy - 5 + i, cx - 2 + i, cy + 6 - i, 0xFF1DB954);
				}
			}
		}

		if (active) {
			drawBorder(g, x - 1, y - 1, size + 2, size + 2, 0xFFFFFFFF);
			drawBorder(g, x, y, size, size, 0xFFFFFFFF);
		} else if (hovered) {
			drawBorder(g, x, y, size, size, 0xCCFFFFFF);
		}
	}

	private void renderRightControls(
			GuiGraphics g,
			int x,
			int topY,
			int mouseX,
			int mouseY
	) {
		boolean spotifyTab = this.activeMode == RailMode.SPOTIFY;
		boolean freeSpotifyDetected = spotifyTab
				&& !this.spotify.isConnected(this.config)
				&& this.spotify.isLocalSpotifyDetected();

		boolean playing = MineRadio6Client.isPlaying();
		String powerLabel = spotifyTab
				? (playing ? "PAUSE" : "PLAY")
				: (playing ? "TURN OFF" : "TURN ON");

		int powerY = freeSpotifyDetected
				? topY + (isCompactHeight() ? 4 : 6)
				: topY + Math.max(12, getActiveTileSize() / 2 - 9);
		int pillW = textWidth(powerLabel) + 26;
		int pillH = 18;
		boolean hovered = isHovered(mouseX, mouseY, x, powerY, pillW, pillH);

		g.fill(x + 2, powerY + 3, x + 14, powerY + 15, hovered ? 0xFFFFFFFF : 0xD8E8EEF6);
		g.drawCenteredString(this.font, "X", x + 8, powerY + 5, 0xFF12161E);
		g.drawString(this.font, powerLabel, x + 19, powerY + 5, hovered ? 0xFFFFFFFF : (playing ? 0xFFE8EEF6 : 0xFF66EE88));
		zone(x, powerY, pillW, pillH, this.power);

		if (freeSpotifyDetected) {
			int step = isCompactHeight() ? 16 : 19;

			int refY = powerY + step;
			int refW = textWidth("REFRESH") + 26;
			boolean refHov = isHovered(mouseX, mouseY, x, refY, refW, pillH);
			g.fill(x + 2, refY + 3, x + 14, refY + 15, refHov ? 0xFF4ADE62 : 0xAA1DB954);
			g.drawCenteredString(this.font, "↻", x + 8, refY + 5, 0xFF0A140D);
			g.drawString(this.font, "REFRESH", x + 19, refY + 5, refHov ? 0xFFFFFFFF : 0xFF66F2A8);
			if (refHov) {
				this.pendingTooltip = "Refresh & reconnect Spotify Desktop";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			zone(x, refY, refW, pillH, this.refresh);

			int apiY = refY + step;
			int apiW = textWidth("API") + 26;
			boolean apiHov = isHovered(mouseX, mouseY, x, apiY, apiW, pillH);
			g.fill(x + 2, apiY + 3, x + 14, apiY + 15, apiHov ? 0xCCFFFFFF : 0x44AEB6C4);
			g.drawCenteredString(this.font, "⚙", x + 8, apiY + 5, apiHov ? 0xFF12161E : 0xDDE6ECF5);
			g.drawString(this.font, "API", x + 19, apiY + 5, apiHov ? 0xFFFFFFFF : 0x99AEB6C4);
			if (apiHov) {
				this.pendingTooltip = "Playlists on wheel via API (remote playback requires Spotify Premium)";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			zone(x, apiY, apiW, pillH, this.settings);
		}
	}

	private void togglePower(List<CarouselItem> items, int activeIdx) {
		this.subtleStatus = "";
		boolean playing = MineRadio6Client.isPlaying();
		if (playing) {
			MineRadio6Client.stopAllAudio();
			return;
		}
		if (this.activeMode == RailMode.SPOTIFY) {
			MineRadio6Client.setSpotifyPlaying(true);
		} else if (!items.isEmpty()) {
			selectAndPlayActiveCarousel(activeIdx);
		}
	}

	private void renderNowPlayingCenter(
			GuiGraphics g,
			List<CarouselItem> items,
			int activeIdx,
			int centerX,
			int y,
			int mouseX,
			int mouseY
	) {
		int count = items.size();
		if (count > 0) {
			int barW = 104;
			int barX = centerX - barW / 2;
			int barY = y + 4;

			g.fill(barX - 24, y, barX - 8, y + 11, 0xD8EEF2F8);
			g.drawCenteredString(this.font, "Q", barX - 16, y + 2, 0xFF12151C);
			zone(barX - 26, y - 2, 20, 15, this.previous);

			g.fill(barX + barW + 8, y, barX + barW + 24, y + 11, 0xD8EEF2F8);
			g.drawCenteredString(this.font, "E", barX + barW + 16, y + 2, 0xFF12151C);
			zone(barX + barW + 6, y - 2, 20, 15, this.next);

			boolean singleFreeTrack = count == 1
					&& this.activeMode == RailMode.SPOTIFY
					&& !this.spotify.isConnected(this.config)
					&& this.spotify.isLocalSpotifyDetected();
			if (singleFreeTrack) {
				g.drawCenteredString(this.font, "PREV  ·  NEXT", centerX, y + 2, 0x77CBD4E1);
			} else {
				g.fill(barX, barY + 1, barX + barW, barY + 3, 0x48FFFFFF);
				int thumbW = Math.max(14, barW / count);
				int thumbX = count <= 1 ? barX : barX + (int) ((barW - thumbW) * (activeIdx / (double) (count - 1)));
				g.fill(thumbX, barY, thumbX + thumbW, barY + 4, 0xFFFFFFFF);
			}
		}

		String line1;
		String line2;
		String line3;
		if (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.OFF) {
			if (this.activeMode == RailMode.SPOTIFY && this.spotify.getLastNowPlaying() != null) {
				SpotifyProvider.NowPlaying np = this.spotify.getLastNowPlaying();
				String npTitle = !np.title().isBlank() ? np.title() : "PAUSED";
				String album = this.spotify.getLastLocalAlbum();
				line1 = (album != null && !album.isBlank() && !album.equalsIgnoreCase(npTitle)) ? album : "SPOTIFY";
				line2 = npTitle;
				if (!np.playing() && !np.artist().equals(this.pausedArtist)) {
					this.pausedArtist = np.artist();
					this.pausedLabel = this.pausedArtist + " · PAUSED";
				}
				line3 = np.artist().isBlank() ? "CLICK COVER OR PRESS X" : np.playing() ? np.artist() : this.pausedLabel;
			} else if (count == 0) {
				line1 = this.activeMode == RailMode.FAVORITES ? "FAVORITES EMPTY"
						: (this.activeMode == RailMode.SPOTIFY ? "SPOTIFY" : "DISCOVER");
				line2 = this.activeMode == RailMode.FAVORITES ? "PIN STATIONS FROM DISCOVER"
						: (this.activeMode == RailMode.SPOTIFY ? "OPEN SPOTIFY DESKTOP" : "SELECT A GENRE BELOW");
				line3 = "";
			} else {
				RadioStation selected = items.get(activeIdx).station();
				line1 = selected.name();
				line2 = "RADIO OFF";
				line3 = "CLICK ANY STATION OR PRESS X";
			}
		} else {
			line1 = this.audio.getCurrentStationName();
			line2 = this.audio.getCurrentTitle();
			line3 = this.audio.getCurrentArtist();
		}

		int maxW = Math.min(360, vw() - 32);
		boolean compact = isCompactHeight();
		g.drawCenteredString(this.font, trim(upper(line1), maxW), centerX, y + (compact ? 14 : 18), 0xFFFFFFFF);
		g.drawCenteredString(this.font, trim(upper(line2), maxW), centerX, y + (compact ? 25 : 31), 0xFFE4E9F2);
		g.drawCenteredString(this.font, trim(upper(line3), maxW), centerX, y + (compact ? 36 : 43), 0xA8C5CEDE);
	}

	private void adjustActiveVolume(int direction) {
		if (this.activeVolIsSpotify) {
			adjustSpotifyVolume(direction * 5);
		} else {
			adjustRadioVolume(direction * 0.05F);
		}
	}

	private void renderMinimalVolumeStrip(GuiGraphics g, int centerX, int y, int mouseX, int mouseY) {
		boolean spotifyPlayingHere = this.activeMode == RailMode.SPOTIFY || "SPOTIFY".equals(this.audio.getCurrentSourceTag())
				&& this.audio.isPlayingOrConnecting()
				&& this.spotify.isAnySpotifyAvailable(this.config);

		float currentVol = spotifyPlayingHere ? this.spotify.getDeviceVolume01() : this.audio.getVolume();
		int pct = spotifyPlayingHere ? this.spotify.getDeviceVolumePercent() : Math.round(currentVol * 100.0F);
		int fillCol = spotifyPlayingHere ? 0xFF1DB954 : 0xEEFFFFFF;

		int stripW = 176;
		int sx = centerX - stripW / 2;

		drawGhostButton(g, sx, y, 16, 14, "−", 0xCCFFFFFF, mouseX, mouseY, this.quieter);

		int trackX = sx + 22;
		int trackW = 104;
		int trackY = y + 6;
		this.activeVolTrackX = trackX;
		this.activeVolTrackY = y;
		this.activeVolTrackW = trackW;
		this.activeVolIsSpotify = spotifyPlayingHere;

		g.fill(trackX, trackY, trackX + trackW, trackY + 2, 0x3CFFFFFF);
		int filled = (int) Math.round(trackW * Math.clamp(currentVol, 0.0F, 1.0F));
		g.fill(trackX, trackY, trackX + filled, trackY + 2, fillCol);
		g.fill(trackX + filled - 2, trackY - 2, trackX + filled + 2, trackY + 4, 0xFFFFFFFF);

		zone(trackX - 2, y, trackW + 4, 14, this.startDrag);
		drawGhostButton(g, trackX + trackW + 6, y, 16, 14, "+", 0xCCFFFFFF, mouseX, mouseY, this.louder);

		String pctTxt = PERCENTAGES[pct];
		g.drawString(this.font, pctTxt, trackX + trackW + 26, y + 3, spotifyPlayingHere ? 0xFF66F2A8 : 0xCCFFFFFF);

		if (this.activeMode == RailMode.RADIO && this.config.isCustomStationIndex(this.selectedRadioIdx)) {
			drawGhostButton(g, sx + stripW + 8, y, 50, 14, "× Unpin", 0xFFF26464, mouseX, mouseY, () -> {
				playClick();
				this.config.removeCustomStationByCombinedIndex(this.selectedRadioIdx);
				this.selectedRadioIdx = this.config.lastStationIndex;
				if (this.audio.isLiveRadioStreaming()) {
					this.audio.stop();
				}
			});
		}
	}

	private void renderCleanFavoritesList(GuiGraphics g, int mouseX, int mouseY) {
		int pw = Math.min(360, vw() - 32);
		int px = (vw() - pw) / 2;
		int py = getPanelY();
		int maxH = Math.min(186, vh() - py - (isCompactHeight() ? 20 : 30));
		if (maxH < 54) {
			this.favoritesMaxScroll = 0.0;
			this.favoritesListW = 0;
			return;
		}
		this.favoritesListX = px;
		this.favoritesListY = py;
		this.favoritesListW = pw;
		this.favoritesListH = maxH;

		g.fill(px, py, px + pw, py + maxH, 0x8A0B0E14);
		g.hLine(px, px + pw - 1, py, 0x55FFFFFF);

		g.drawString(this.font, "PINNED LIVE STATIONS", px + 10, py + 7, 0xDDFFFFFF);
		drawGhostButton(g, px + pw - 58, py + 4, 52, 14, "+ URL", 0xFF72F2C8, mouseX, mouseY, () -> {
			playClick();
			setDrawer(SubDrawer.ADD_STREAM);
		});

		int listTop = py + 24;
		int listBottom = py + maxH - 16;
		int viewportH = Math.max(22, listBottom - listTop);
		int rowH = 22;
		int rowGap = 2;

		if (this.config.customStations.isEmpty()) {
			this.favoritesMaxScroll = 0.0;
			this.favoritesScroll = 0.0;
			g.drawCenteredString(this.font, "Pin stations from DISCOVER (+) or click '+ URL' above.",
					px + pw / 2, py + maxH / 2 - 4, 0x99CBD4E1);
		} else {
			int totalH = this.config.customStations.size() * (rowH + rowGap) - rowGap;
			this.favoritesMaxScroll = Math.max(0.0, totalH - viewportH);
			this.favoritesScroll = Math.clamp(this.favoritesScroll, 0.0, this.favoritesMaxScroll);
			this.favoritesTrackTop = listTop;
			this.favoritesTrackViewportH = viewportH;
			boolean hasSb = this.favoritesMaxScroll > 0.5;
			int rightPad = hasSb ? 12 : 6;

			float sc = getUiScale(); g.enableScissor(Math.round((px + 1) * sc), Math.round(listTop * sc), Math.round((px + pw - 1) * sc), Math.round(listBottom * sc));
			int drawY = listTop - (int) Math.round(this.favoritesScroll);
			for (int i = 0; i < this.config.customStations.size(); i++) {
				int rowY = drawY + i * (rowH + rowGap);
				if (rowY + rowH < listTop || rowY > listBottom) {
					continue;
				}
				final int customIdx = i;
				RadioStation st = this.config.customStations.get(i);
				boolean selected = this.selectedFavoriteIdx == i;
				boolean inClip = mouseY >= listTop && mouseY <= listBottom;
				boolean hov = inClip && isHovered(mouseX, mouseY, px + 6, rowY, pw - 6 - rightPad, rowH);
				g.fill(px + 6, rowY, px + pw - rightPad, rowY + rowH, selected ? 0x44FFFFFF : (hov ? 0x33FFFFFF : 0x22000000));
				g.fill(px + 6, rowY + 3, px + 8, rowY + rowH - 3, st.accentColor());

				int delX = px + pw - rightPad - 18;
				int favTextX = px + 15;
				if (this.config.showSpotifyCoverArt && !st.safeImageUrl().isBlank()) {
					int tx = px + 11;
					int ty = rowY + 3;
					if (CoverArtCache.drawCover(g, st.safeImageUrl(), tx, ty, 16, 1.0F)) {
						favTextX = tx + 22;
					}
				}
				g.drawString(this.font, trim(st.name(), (delX - 4) - favTextX), favTextX, rowY + 7, (selected || hov) ? 0xFFFFFFFF : 0xDDE2E7F0);

				boolean delHov = inClip && isHovered(mouseX, mouseY, delX, rowY + 3, 16, 16);
				g.drawCenteredString(this.font, "×", delX + 8, rowY + 7, delHov ? 0xFFFF6B6B : 0x88AEB6C4);

				int clipTop = Math.max(listTop, rowY);
				int clipH = Math.min(rowY + rowH, listBottom) - clipTop;
				if (clipH > 0) {
					zone(px + 6, clipTop, (delX - 2) - (px + 6), clipH, () -> selectAndPlayActiveCarousel(customIdx));
					zone(delX, clipTop, 16, clipH, () -> {
						playClick();
						this.config.removeCustomStation(customIdx);
						this.selectedRadioIdx = this.config.lastStationIndex;
						if (customIdx <= this.selectedFavoriteIdx) {
							this.selectedFavoriteIdx = Math.max(0, this.selectedFavoriteIdx - 1);
						}
						saveSessionState();
					});
				}
			}
			g.disableScissor();

			if (hasSb) {
				int sbX = px + pw - 8;
				this.favoritesThumbH = Math.max(18, (int) (viewportH * (viewportH / (double) totalH)));
				int thumbY = listTop + (int) ((viewportH - this.favoritesThumbH) * (this.favoritesScroll / this.favoritesMaxScroll));
				boolean sbHov = isHovered(mouseX, mouseY, sbX - 2, listTop, 8, viewportH) || this.draggingScroll == ScrollTarget.FAVORITES;
				g.fill(sbX, listTop, sbX + 4, listBottom, 0x33FFFFFF);
				g.fill(sbX, thumbY, sbX + 4, thumbY + this.favoritesThumbH, sbHov ? 0xFFFFFFFF : 0xAAFFFFFF);
				zone(sbX - 2, listTop, 8, viewportH, () -> {
					this.draggingScroll = ScrollTarget.FAVORITES;
					applyScrollFromMouseY(this.clickY, ScrollTarget.FAVORITES);
				});
			}
		}

		if (!this.subtleStatus.isBlank()) {
			g.drawString(this.font, trim(this.subtleStatus, pw - 16), px + 10, py + maxH - 13, this.subtleStatusColor);
		}
	}

	private void renderCleanSpotifyPanel(GuiGraphics g, int centerX, int mouseX, int mouseY) {
		int pw = Math.min(368, vw() - 32);
		int px = (vw() - pw) / 2;
		boolean connected = this.spotify.isConnected(this.config);
		boolean localDetected = this.spotify.isLocalSpotifyDetected();
		int baseCtrlY = getVolumeY();

		// Desktop-only mode (no API connected): omit bottom playlist card
		if (!connected) {
			this.spotifyTrackMaxScroll = 0;
			this.spotifyListX = 0;
			this.spotifyListY = 0;
			this.spotifyListW = 0;
			this.spotifyListH = 0;

			if (localDetected) {
				renderMinimalVolumeStrip(g, centerX, baseCtrlY, mouseX, mouseY);
				if (!this.subtleStatus.isBlank()) {
					g.drawCenteredString(this.font, trim(this.subtleStatus, 320), centerX, baseCtrlY + 20, this.subtleStatusColor);
				}
			} else {
				// Compact status panel when Spotify Desktop is not detected
				g.drawCenteredString(this.font, "Open Spotify Desktop to control playback — no login required.", centerX, baseCtrlY + 4, 0xCCE2E7F0);
				int btnW = 114;
				int gap = 8;
				int bx = centerX - (btnW * 2 + gap) / 2;
				int btnY = this.layout.controlsY();
				drawPillButton(g, bx, btnY, btnW, 18, "↻ Refresh Spotify", 0xFF66F2A8, 0x441DB954, 0x771DB954, mouseX, mouseY, this.refresh);
				if (isHovered(mouseX, mouseY, bx, btnY, btnW, 18)) {
					this.pendingTooltip = "Not detecting? Open Spotify Desktop on this PC and play a song first.";
					this.tooltipX = mouseX;
					this.tooltipY = mouseY;
				}
				if (isHovered(mouseX, mouseY, bx + btnW + gap, btnY, btnW, 18)) {
					this.pendingTooltip = "Connect Spotify API for playlists (remote playback requires Spotify Premium)";
					this.tooltipX = mouseX;
					this.tooltipY = mouseY;
				}
				drawPillButton(g, bx + btnW + gap, btnY, btnW, 18, "⚙ Connect API", 0xDDE6ECF5, 0x380D1016, 0x48FFFFFF, mouseX, mouseY, this.settings);
				if (!this.subtleStatus.isBlank()) {
					g.drawCenteredString(this.font, trim(this.subtleStatus, 320), centerX, btnY + 24, this.subtleStatusColor);
				}
			}
			return;
		}

		// OAuth Connected Mode (Premium or Hybrid Free with Playlists)
		boolean freeControls = this.spotify.isPremiumRequired();
		int ctrlY = baseCtrlY;
		int ctrlW = 336;
		int cx = centerX - ctrlW / 2;

		if (freeControls) {
			int devW = 104;
			boolean devHov = isHovered(mouseX, mouseY, cx, ctrlY, devW, 14);
			g.fill(cx, ctrlY, cx + devW, ctrlY + 14, devHov ? 0x3A1DB954 : 0x26000000);
			g.drawCenteredString(this.font, "PC: Spotify", cx + devW / 2, ctrlY + 3, 0xFF66F2A8);
			if (devHov) {
				this.pendingTooltip = "Playlists via API · playback via Spotify Desktop";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}

			int trX = cx + devW + 6;
			drawGhostButton(g, trX, ctrlY, 20, 14, "⏮", 0xEEFFFFFF, mouseX, mouseY, this.skipPrevious);
			drawGhostButton(g, trX + 22, ctrlY, 22, 14, MineRadio6Client.spotifyPlaying() ? "⏸" : "▶",
					0xFF1DB954, mouseX, mouseY, this.playPause);
			drawGhostButton(g, trX + 46, ctrlY, 20, 14, "⏭", 0xEEFFFFFF, mouseX, mouseY, this.skipNext);

			int volX = trX + 72;
			drawGhostButton(g, volX, ctrlY, 14, 14, "−", 0xCCFFFFFF, mouseX, mouseY, this.quieter);
			int trackX = volX + 18;
			int trackW = 74;
			this.activeVolTrackX = trackX;
			this.activeVolTrackY = ctrlY;
			this.activeVolTrackW = trackW;
			this.activeVolIsSpotify = true;

			int spVolPct = this.spotify.getDeviceVolumePercent();
			g.fill(trackX, ctrlY + 6, trackX + trackW, ctrlY + 8, 0x3CFFFFFF);
			int filled = (int) Math.round(trackW * (spVolPct / 100.0));
			g.fill(trackX, ctrlY + 6, trackX + filled, ctrlY + 8, 0xFF1DB954);
			g.fill(trackX + filled - 2, ctrlY + 4, trackX + filled + 2, ctrlY + 10, 0xFFFFFFFF);
			zone(trackX - 2, ctrlY, trackW + 4, 14, this.startDrag);
			drawGhostButton(g, trackX + trackW + 4, ctrlY, 14, 14, "+", 0xCCFFFFFF, mouseX, mouseY, this.louder);
			g.drawString(this.font, PERCENTAGES[spVolPct], trackX + trackW + 22, ctrlY + 3, 0xFF66F2A8);
		} else {
			String devLabel = this.spotify.getActiveDeviceLabel();
			if (devLabel == null || devLabel.isBlank()) {
				devLabel = "PC: Checking...";
			}
			int devW = 118;
			boolean devIsPc = this.spotify.isActiveDeviceComputer();
			int devColor = devIsPc ? 0xFF66F2A8 : 0xFFF0B84C;
			boolean devHov = isHovered(mouseX, mouseY, cx, ctrlY, devW, 14);
			g.fill(cx, ctrlY, cx + devW, ctrlY + 14, devHov ? 0x3AFFFFFF : 0x26000000);
			g.drawCenteredString(this.font, trim(devLabel, devW - 8), cx + devW / 2, ctrlY + 3, devHov ? 0xFFFFFFFF : devColor);
			if (devHov) {
				this.pendingTooltip = devIsPc
						? "Playing on PC — click to switch Spotify device"
						: "Click to switch Spotify device (open Spotify on PC to play here)";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			zone(cx, ctrlY, devW, 14, () -> {
				playClick();
				this.subtleStatus = "Switching Spotify device...";
				this.subtleStatusColor = 0xFF1DB954;
				long revision = this.libraryRevision;
				this.spotify.cycleTargetDeviceAsync(this.config).thenAcceptAsync(dev -> {
					if (currentLibrary(revision) && this.activeMode == RailMode.SPOTIFY) {
						this.subtleStatus = this.spotify.getStatusMessage();
						this.subtleStatusColor = dev != null ? 0xFF4ADE62 : 0xFFF0B84C;
						MineRadio6Client.requestSpotifyPoll();
					}
				}, this.minecraft);
			});

			drawGhostButton(g, cx + devW + 6, ctrlY, 50, 14, this.spotify.isShuffleEnabled() ? "⇄ ON" : "⇄ Shuf",
					this.spotify.isShuffleEnabled() ? 0xFF1DB954 : 0xAAAEB6C4, mouseX, mouseY, () -> {
						playClick();
						long revision = this.libraryRevision;
						this.spotify.toggleShuffleAsync(this.config).thenAcceptAsync(ok -> {
							if (currentLibrary(revision) && this.activeMode == RailMode.SPOTIFY) {
								this.subtleStatus = this.spotify.getStatusMessage();
								this.subtleStatusColor = ok ? 0xFF4ADE62 : 0xFFF0B84C;
							}
						}, this.minecraft);
					});

			int volX = cx + devW + 62;
			drawGhostButton(g, volX, ctrlY, 14, 14, "−", 0xCCFFFFFF, mouseX, mouseY, this.quieter);
			int trackX = volX + 18;
			int trackW = 78;
			this.activeVolTrackX = trackX;
			this.activeVolTrackY = ctrlY;
			this.activeVolTrackW = trackW;
			this.activeVolIsSpotify = true;

			int spVolPct = this.spotify.getDeviceVolumePercent();
			g.fill(trackX, ctrlY + 6, trackX + trackW, ctrlY + 8, 0x3CFFFFFF);
			int filled = (int) Math.round(trackW * (spVolPct / 100.0));
			g.fill(trackX, ctrlY + 6, trackX + filled, ctrlY + 8, 0xFF1DB954);
			g.fill(trackX + filled - 2, ctrlY + 4, trackX + filled + 2, ctrlY + 10, 0xFFFFFFFF);
			zone(trackX - 2, ctrlY, trackW + 4, 14, this.startDrag);
			drawGhostButton(g, trackX + trackW + 4, ctrlY, 14, 14, "+", 0xCCFFFFFF, mouseX, mouseY, this.louder);
			g.drawString(this.font, PERCENTAGES[spVolPct], trackX + trackW + 22, ctrlY + 3, 0xFF66F2A8);
		}

		// Scrollable track list for the centered Spotify playlist
		int py = getPanelY();
		int maxH = Math.min(186, vh() - py - (isCompactHeight() ? 20 : 30));
		if (maxH < 54) {
			return;
		}
		this.spotifyListX = px;
		this.spotifyListY = py;
		this.spotifyListW = pw;
		this.spotifyListH = maxH;

		g.fill(px, py, px + pw, py + maxH, 0x8A0B0E14);
		g.hLine(px, px + pw - 1, py, 0xAA1DB954);

		SpotifyProvider.SpotifyPlaylist activePl = !this.spotifyPlaylists.isEmpty()
				? this.spotifyPlaylists.get(Math.floorMod(this.selectedSpotifyIdx, this.spotifyPlaylists.size()))
				: null;

		if (activePl != this.headerPlaylist) {
			this.headerPlaylist = activePl;
			this.loadingText = activePl == null ? "" : "Loading songs in " + activePl.name() + "...";
			this.renderedTracks = null;
			this.playlistHeader = activePl == null ? "SPOTIFY" : upper(activePl.name())
					+ (activePl.trackCount() > 0 ? "  ·  " + activePl.trackCount() + " SONGS" : "");
		}
		g.drawString(this.font, trim(this.playlistHeader, pw - 74), px + 10, py + 7, 0xFF1DB954);

		drawGhostButton(g, px + pw - 62, py + 4, 56, 14, "↻ Sync", 0xAAFFFFFF, mouseX, mouseY, () -> {
			playClick();
			this.session.spotifyTracksCache.clear();
			this.spotify.fetchDevicesAsync(this.config);
			refreshSpotifyPlaylists();
			refreshSpotifyBridge();
		});

		if (activePl == null) {
			g.drawCenteredString(this.font, this.loadingPlaylists ? "Loading your Spotify playlists..." : trim(this.spotify.getStatusMessage(), pw - 20), px + pw / 2, py + maxH / 2 - 4, 0x99CBD4E1);
			return;
		}

		List<SpotifyProvider.SpotifyTrack> tracks = this.session.spotifyTracksCache.get(activePl.id());

		int listTop = py + 23;
		int listBottom = py + maxH - 16;
		int viewportH = Math.max(24, listBottom - listTop);

		if (tracks == null || tracks.isEmpty()) {
			this.spotifyTrackMaxScroll = 0;
		}
		if (tracks == null) {
			g.drawCenteredString(this.font, trim(this.loadingText, pw - 20), px + pw / 2, listTop + viewportH / 2 - 4, 0x99CBD4E1);
		} else if (tracks.isEmpty()) {
			g.drawCenteredString(this.font, "No songs found in this playlist.", px + pw / 2, listTop + viewportH / 2 - 4, 0x99CBD4E1);
		} else {
			int rowH = 22;
			int rowGap = 2;
			if (tracks != this.renderedTracks) {
				this.renderedTracks = tracks;
				this.trackLabels = new String[tracks.size()];
				this.durations = new String[tracks.size()];
				this.trackActions = new Runnable[tracks.size()];
				for (int i = 0; i < tracks.size(); i++) {
					var track = tracks.get(i);
					this.durations[i] = track.formattedDuration();
					this.trackActions[i] = () -> playSpecificSpotifyTrack(activePl, track);
					this.trackLabels[i] = (i + 1) + ". " + track.title() + (track.artist().isBlank() ? "" : " · " + track.artist());
				}
			}
			int totalH = tracks.size() * (rowH + rowGap) - rowGap;
			this.spotifyTrackMaxScroll = Math.max(0.0, totalH - viewportH);
			this.spotifyTrackScroll = Math.clamp(this.spotifyTrackScroll, 0.0, this.spotifyTrackMaxScroll);

			float sc = getUiScale(); g.enableScissor(Math.round((px + 1) * sc), Math.round(listTop * sc), Math.round((px + pw - 1) * sc), Math.round(listBottom * sc));
			int drawY = listTop - (int) Math.round(this.spotifyTrackScroll);
			String nowTitle = this.audio.getCurrentTitle();

			int firstRow = Math.max(0, (listTop - drawY) / (rowH + rowGap));
			for (int i = firstRow; i < tracks.size() && drawY + i * (rowH + rowGap) < listBottom; i++) {
				SpotifyProvider.SpotifyTrack track = tracks.get(i);
				int ry = drawY + i * (rowH + rowGap);
				if (ry + rowH >= listTop && ry <= listBottom) {
					boolean inClip = mouseY >= listTop && mouseY <= listBottom;
					boolean hov = inClip && isHovered(mouseX, mouseY, px + 6, ry, pw - 18, rowH);
					boolean isNowPlaying = "SPOTIFY".equals(this.audio.getCurrentSourceTag())
							&& nowTitle != null && !nowTitle.isBlank()
							&& track.title().equalsIgnoreCase(nowTitle)
							&& track.artist().equalsIgnoreCase(this.audio.getCurrentArtist());

					g.fill(px + 6, ry, px + pw - 12, ry + rowH,
							isNowPlaying ? 0x441DB954 : (hov ? 0x33FFFFFF : 0x22000000));
					g.fill(px + 6, ry + 3, px + 8, ry + rowH - 3, isNowPlaying ? 0xFF1DB954 : (hov ? 0xFFFFFFFF : 0x661DB954));

					String dur = this.durations[i];
					int durW = textWidth(dur);
					int textX = px + 14;
					if (this.config.showSpotifyCoverArt) {
						int thumbX = px + 11;
						int thumbY = ry + 3;
						int thumbSize = 16;
						if (!CoverArtCache.drawCover(g, track.imageUrl(), thumbX, thumbY, thumbSize, 1.0F)) {
							g.fill(thumbX, thumbY, thumbX + thumbSize, thumbY + thumbSize, 0x551DB954);
						}
						textX = thumbX + thumbSize + 6;
					}
					String label = this.trackLabels[i];
					int availW = (px + pw - 20 - durW) - textX;
					g.drawString(this.font, trim(label, availW), textX, ry + 7,
							isNowPlaying ? 0xFF66F2A8 : (hov ? 0xFFFFFFFF : 0xDDE2E7F0));
					if (!dur.isEmpty()) {
						g.drawString(this.font, dur, px + pw - 16 - durW, ry + 7, 0x88AEB6C4);
					}

					if (ry < listBottom && ry + rowH > listTop) {
						zone(px + 6, Math.max(listTop, ry), pw - 18,
								Math.min(ry + rowH, listBottom) - Math.max(listTop, ry),
								this.trackActions[i]);
					}
				}
			}
			g.disableScissor();

			// Draggable Spotify track list scrollbar
			if (this.spotifyTrackMaxScroll > 0.5) {
				int sbX = px + pw - 8;
				this.spotifyTrackTop = listTop;
				this.spotifyTrackViewportH = viewportH;
				this.spotifyThumbH = Math.max(18, (int) (viewportH * (viewportH / (double) totalH)));
				int thumbY = listTop + (int) ((viewportH - this.spotifyThumbH) * (this.spotifyTrackScroll / this.spotifyTrackMaxScroll));
				boolean sbHov = isHovered(mouseX, mouseY, sbX - 2, listTop, 8, viewportH) || this.draggingScroll == ScrollTarget.SPOTIFY;
				g.fill(sbX, listTop, sbX + 4, listBottom, 0x33FFFFFF);
				g.fill(sbX, thumbY, sbX + 4, thumbY + this.spotifyThumbH, sbHov ? 0xFF4ADE62 : 0xCC1DB954);
				zone(sbX - 2, listTop, 8, viewportH, () -> {
					this.draggingScroll = ScrollTarget.SPOTIFY;
					applyScrollFromMouseY(this.clickY, ScrollTarget.SPOTIFY);
				});
			}
		}

		if (!this.subtleStatus.isBlank()) {
			g.drawString(this.font, trim(this.subtleStatus, pw - 16), px + 10, py + maxH - 13, this.subtleStatusColor);
		}
	}

	private void playSpecificSpotifyTrack(SpotifyProvider.SpotifyPlaylist pl, SpotifyProvider.SpotifyTrack track) {
		playClick();
		playSpotifyContext(pl, track);
	}

	private void playSpotifyContext(SpotifyProvider.SpotifyPlaylist pl, SpotifyProvider.SpotifyTrack track) {
		this.subtleStatus = "Starting " + (track == null ? pl.name() : track.title()) + "...";
		this.subtleStatusColor = 0xFF1DB954;
		MineRadio6Client.playSpotifyContext(pl.uri(), track == null ? null : track.uri(), ok -> {
			if (this.minecraft.screen == this && this.activeMode == RailMode.SPOTIFY) {
				this.subtleStatus = this.spotify.getStatusMessage();
				this.subtleStatusColor = ok ? 0xFF4ADE62 : 0xFFF26464;
			}
		});
	}

	private void adjustSpotifyVolume(int deltaPercent) {
		playClick();
		int nextPct = Math.clamp(this.spotify.getDeviceVolumePercent() + deltaPercent, 0, 100);
		this.spotify.setVolumePercentAsync(this.config, nextPct);
	}

	private void applyVolumeFromMouseX(double mx, boolean isSpotify, boolean sendImmediately) {
		if (this.activeVolTrackW <= 0) {
			return;
		}
		double ratio = Math.clamp((mx - this.activeVolTrackX) / (double) this.activeVolTrackW, 0.0, 1.0);
		int pct = (int) Math.round(ratio * 100.0);
		if (isSpotify) {
			long now = System.currentTimeMillis();
			if (sendImmediately || now - this.lastDragSpotifySendMs >= 90L) {
				this.lastDragSpotifySendMs = now;
				this.spotify.setVolumePercentAsync(this.config, pct);
			}
		} else {
			this.config.volume = pct / 100.0F;
			this.audio.setVolume(this.config.volume);
			if (sendImmediately) {
				this.config.save();
			}
		}
	}

	private void renderCleanDiscoverPanel(GuiGraphics g, int mouseX, int mouseY) {
		int pw = Math.min(360, vw() - 32);
		int px = (vw() - pw) / 2;
		int py = getPanelY();
		int maxH = Math.min(200, vh() - py - (isCompactHeight() ? 20 : 28));
		if (maxH < 66) {
			this.discoverMaxScroll = 0.0;
			this.discoverListW = 0;
			return;
		}
		this.discoverListX = px;
		this.discoverListY = py;
		this.discoverListW = pw;
		this.discoverListH = maxH;

		g.fill(px, py, px + pw, py + maxH, 0x8A0B0E14);
		g.hLine(px, px + pw - 1, py, 0x55FFFFFF);

		// 1-click genre chips
		int chipX = px + 8;
		int chipY = py + 5;
		for (String[] chip : GENRE_CHIPS) {
			String label = chip[0];
			String tag = chip[1];
			int cw = textWidth(label) + 10;
			if (chipX + cw > px + pw - 8) {
				break;
			}
			boolean active = tag.equals(this.activeGenreChip);
			boolean hov = isHovered(mouseX, mouseY, chipX, chipY, cw, 14);
			g.fill(chipX, chipY, chipX + cw, chipY + 14, active ? 0xCCFFFFFF : (hov ? 0x44FFFFFF : 0x22FFFFFF));
			g.drawCenteredString(this.font, label, chipX + cw / 2, chipY + 3, active ? 0xFF10131A : 0xDDE6ECF5);
			zone(chipX, chipY, cw, 14, () -> runDiscoverTag(tag));
			chipX += cw + 4;
		}

		drawGhostButton(g, px + pw - 58, getDiscoverSearchY(), 50, 18, this.busyLoading ? "..." : "Search", 0xFFFFFFFF, mouseX, mouseY, this::runDiscoverSearch);

		int listTop = getDiscoverListY();
		int listBottom = py + maxH - 16;
		int viewportH = Math.max(20, listBottom - listTop);
		int rowH = isCompactHeight() ? 19 : 22;
		int rowGap = 2;

		if (this.discoveredStations.isEmpty()) {
			this.discoverMaxScroll = 0.0;
			this.discoverScroll = 0.0;
			String msg = this.busyLoading ? "Finding live stations..." : "Pick a genre above or search 40,000+ live stations";
			g.drawCenteredString(this.font, msg, px + pw / 2, listTop + 18, 0x99CBD4E1);
		} else {
			int totalH = this.discoveredStations.size() * (rowH + rowGap) - rowGap;
			this.discoverMaxScroll = Math.max(0.0, totalH - viewportH);
			this.discoverScroll = Math.clamp(this.discoverScroll, 0.0, this.discoverMaxScroll);
			this.discoverTrackTop = listTop;
			this.discoverTrackViewportH = viewportH;
			boolean hasSb = this.discoverMaxScroll > 0.5;
			int rightPad = hasSb ? 12 : 6;

			float sc = getUiScale(); g.enableScissor(Math.round((px + 1) * sc), Math.round(listTop * sc), Math.round((px + pw - 1) * sc), Math.round(listBottom * sc));
			int drawY = listTop - (int) Math.round(this.discoverScroll);

			for (int i = 0; i < this.discoveredStations.size(); i++) {
				int rowY = drawY + i * (rowH + rowGap);
				if (rowY + rowH < listTop || rowY > listBottom) {
					continue;
				}
				final int stationIdx = i;
				RadioBrowserProvider.DiscoveredStation st = this.discoveredStations.get(i);
				boolean selected = this.selectedDiscoverIdx == i;
				boolean inClip = mouseY >= listTop && mouseY <= listBottom;
				boolean hov = inClip && isHovered(mouseX, mouseY, px + 6, rowY, pw - 6 - rightPad, rowH);
				boolean pinned = this.config.hasCustomStreamUrl(st.streamUrl());

				g.fill(px + 6, rowY, px + pw - rightPad, rowY + rowH, selected ? 0x44FFFFFF : (hov ? 0x30FFFFFF : 0x22000000));
				g.fill(px + 6, rowY + 3, px + 8, rowY + rowH - 3, selected ? 0xFF4ADE62 : (hov ? 0xFF66E4FF : 0x8866E4FF));

				// Country flag, bitrate, and pin button (leaving room for scrollbar)
				int pinX = px + pw - rightPad - 18;
				String bitrateText = st.bitrate() > 0 ? st.bitrate() + "k" : "MP3";
				int brW = textWidth(bitrateText);
				int brRightX = pinX - 6;
				int flagX = brRightX - 28 - PixelFlagRenderer.FLAG_W - 6;
				int flagY = rowY + (rowH - PixelFlagRenderer.FLAG_H) / 2;

				int discTextX = px + 14;
				if (this.config.showSpotifyCoverArt && !st.safeImageUrl().isBlank()) {
					int tx = px + 11;
					int ty = rowY + (rowH - 16) / 2;
					if (CoverArtCache.drawCover(g, st.safeImageUrl(), tx, ty, 16, 1.0F)) {
						discTextX = tx + 22;
					}
				}
				g.drawString(this.font, trim(st.name(), flagX - discTextX - 4), discTextX, rowY + (rowH - 8) / 2, (selected || hov) ? 0xFFFFFFFF : 0xDDE2E7F0);

				PixelFlagRenderer.drawFlag(g, st.countryCode(), flagX, flagY);
				if (inClip && isHovered(mouseX, mouseY, flagX - 2, flagY - 2, PixelFlagRenderer.FLAG_W + 4, PixelFlagRenderer.FLAG_H + 4)) {
					this.pendingTooltip = PixelFlagRenderer.getFullCountryName(st.countryCode(), st.countryName());
					this.tooltipX = mouseX;
					this.tooltipY = mouseY;
				}

				g.drawString(this.font, bitrateText, brRightX - brW, rowY + (rowH - 8) / 2, 0x88AEB6C4);

				boolean pinHov = inClip && isHovered(mouseX, mouseY, pinX, rowY + 2, 16, rowH - 4);
				g.drawCenteredString(this.font, pinned ? "✓" : "+", pinX + 8, rowY + (rowH - 8) / 2,
						pinned ? 0xFF4ADE62 : (pinHov ? 0xFFFFFFFF : 0xAAAEB6C4));

				int clipTop = Math.max(listTop, rowY);
				int clipH = Math.min(rowY + rowH, listBottom) - clipTop;
				if (clipH > 0) {
					// Clicking a row plays the station and centers it on the wheel
					zone(px + 6, clipTop, (pinX - 2) - (px + 6), clipH, () -> selectAndPlayActiveCarousel(stationIdx));
					// Pin "+" button
					zone(pinX, clipTop, 16, clipH, () -> {
						playClick();
						if (!pinned) {
							this.config.addCustomStation(st.toRadioStation());
							this.subtleStatus = "Pinned '" + st.name() + "' to RADIO & FAVORITES!";
							this.subtleStatusColor = 0xFF4ADE62;
						}
					});
				}
			}
			g.disableScissor();

			// Draggable Discover list scrollbar
			if (hasSb) {
				int sbX = px + pw - 8;
				this.discoverThumbH = Math.max(18, (int) (viewportH * (viewportH / (double) totalH)));
				int thumbY = listTop + (int) ((viewportH - this.discoverThumbH) * (this.discoverScroll / this.discoverMaxScroll));
				boolean sbHov = isHovered(mouseX, mouseY, sbX - 2, listTop, 8, viewportH) || this.draggingScroll == ScrollTarget.DISCOVER;
				g.fill(sbX, listTop, sbX + 4, listBottom, 0x33FFFFFF);
				g.fill(sbX, thumbY, sbX + 4, thumbY + this.discoverThumbH, sbHov ? 0xFF66E4FF : 0xCC99DCFF);
				zone(sbX - 2, listTop, 8, viewportH, () -> {
					this.draggingScroll = ScrollTarget.DISCOVER;
					applyScrollFromMouseY(this.clickY, ScrollTarget.DISCOVER);
				});
			}
		}

		if (!this.subtleStatus.isBlank()) {
			g.drawString(this.font, trim(this.subtleStatus, pw - 16), px + 10, py + maxH - 13, this.subtleStatusColor);
		}
	}

	private void ensureDiscoverSelectionVisible() {
		if (this.discoverTrackViewportH <= 0 || this.discoverMaxScroll <= 0.5) {
			return;
		}
		int rowStep = (isCompactHeight() ? 19 : 22) + 2;
		double rowTop = this.selectedDiscoverIdx * (double) rowStep;
		double rowBot = rowTop + rowStep - 2;
		if (rowTop < this.discoverScroll) {
			this.discoverScroll = Math.clamp(rowTop, 0.0, this.discoverMaxScroll);
		} else if (rowBot > this.discoverScroll + this.discoverTrackViewportH) {
			this.discoverScroll = Math.clamp(rowBot - this.discoverTrackViewportH, 0.0, this.discoverMaxScroll);
		}
	}

	private void ensureFavoritesSelectionVisible() {
		if (this.favoritesTrackViewportH <= 0 || this.favoritesMaxScroll <= 0.5) {
			return;
		}
		int rowStep = 24;
		double rowTop = this.selectedFavoriteIdx * (double) rowStep;
		double rowBot = rowTop + 22;
		if (rowTop < this.favoritesScroll) {
			this.favoritesScroll = Math.clamp(rowTop, 0.0, this.favoritesMaxScroll);
		} else if (rowBot > this.favoritesScroll + this.favoritesTrackViewportH) {
			this.favoritesScroll = Math.clamp(rowBot - this.favoritesTrackViewportH, 0.0, this.favoritesMaxScroll);
		}
	}

	private void applyScrollFromMouseY(double my, ScrollTarget target) {
		int trackTop;
		int viewportH;
		int thumbH;
		double maxScroll;
		switch (target) {
			case DISCOVER -> {
				trackTop = this.discoverTrackTop;
				viewportH = this.discoverTrackViewportH;
				thumbH = this.discoverThumbH;
				maxScroll = this.discoverMaxScroll;
			}
			case FAVORITES -> {
				trackTop = this.favoritesTrackTop;
				viewportH = this.favoritesTrackViewportH;
				thumbH = this.favoritesThumbH;
				maxScroll = this.favoritesMaxScroll;
			}
			case SPOTIFY -> {
				trackTop = this.spotifyTrackTop;
				viewportH = this.spotifyTrackViewportH;
				thumbH = this.spotifyThumbH;
				maxScroll = this.spotifyTrackMaxScroll;
			}
			default -> {
				return;
			}
		}
		int travel = Math.max(1, viewportH - thumbH);
		double ratio = Math.clamp((my - trackTop - thumbH / 2.0) / travel, 0.0, 1.0);
		double next = ratio * maxScroll;
		switch (target) {
			case DISCOVER -> this.discoverScroll = next;
			case FAVORITES -> this.favoritesScroll = next;
			case SPOTIFY -> this.spotifyTrackScroll = next;
			default -> {
			}
		}
	}

	private void renderHoverTooltip(GuiGraphics g, String text, int mx, int my) {
		int padX = 6;
		text = trim(text, vw() - 24);
		int tw = textWidth(text) + padX * 2;
		int th = 16;
		int tx = Math.min(mx + 10, vw() - tw - 6);
		int ty = Math.max(6, my - 20);
		g.fill(tx, ty, tx + tw, ty + th, 0xF010131A);
		drawBorder(g, tx, ty, tw, th, 0xCCFFFFFF);
		g.drawString(this.font, text, tx + padX, ty + 4, 0xFFFFFFFF);
	}

	private int getSettingsDrawerY() {
		int ph = getSettingsDrawerH();
		int bottomPad = isCompactHeight() ? 18 : 26;
		return Math.max(8, Math.min(getPanelY() - 16, vh() - ph - bottomPad));
	}

	private int getAddStreamDrawerY() {
		int ph = 128;
		int bottomPad = isCompactHeight() ? 18 : 26;
		return Math.max(8, Math.min(getPanelY() - 10, vh() - ph - bottomPad));
	}

	private void renderCleanDrawer(GuiGraphics g, int mouseX, int mouseY) {
		int pw = Math.min(340, vw() - 28);
		int ph = this.activeDrawer == SubDrawer.SETTINGS ? getSettingsDrawerH() : 128;
		int px = (vw() - pw) / 2;
		int py = this.activeDrawer == SubDrawer.SETTINGS ? getSettingsDrawerY() : getAddStreamDrawerY();

		g.fill(px, py, px + pw, py + ph, 0xDD0D1017);
		g.hLine(px, px + pw - 1, py, 0xAAFFFFFF);
		drawBorder(g, px, py, pw, ph, 0x44FFFFFF);

		if (this.activeDrawer == SubDrawer.ADD_STREAM) {
			g.drawCenteredString(this.font, "ADD CUSTOM LIVE RADIO URL", px + pw / 2, py + 9, 0xFF72F2C8);
			g.drawString(this.font, "Station Name", px + 14, py + 25, 0x99CBD4E1);
			g.drawString(this.font, this.invalidStreamUrl ? "Enter a valid HTTP or HTTPS stream URL" : "Stream URL (MP3 / Icecast)",
					px + 14, py + 61, this.invalidStreamUrl ? 0xFFFF8383 : 0x99CBD4E1);

			drawGhostButton(g, px + pw / 2 - 76, py + ph - 24, 70, 16, "Save", 0xFF4ADE62, mouseX, mouseY, () -> {
				String url = this.secondaryInput.getValue().trim();
				if (!RadioBrowserProvider.isHttpUrl(url)) {
					this.invalidStreamUrl = true;
					return;
				}
				this.config.addCustomStation(this.primaryInput.getValue(), url);
				this.selectedRadioIdx = RadioStation.defaults().size() + this.config.customStationIndex(url);
				this.activeMode = RailMode.RADIO;
				this.activeDrawer = SubDrawer.NONE;
				rebuildInputWidgets();
				selectAndPlayActiveCarousel(this.selectedRadioIdx);
			});
			drawGhostButton(g, px + pw / 2 + 6, py + ph - 24, 70, 16, "Cancel", 0xFFB8C0CF, mouseX, mouseY, () -> {
				playClick();
				this.activeDrawer = SubDrawer.NONE;
				rebuildInputWidgets();
			});
		} else if (this.activeDrawer == SubDrawer.SETTINGS) {
			boolean compact = isCompactHeight();
			g.drawCenteredString(this.font, "SETTINGS", px + pw / 2, py + (compact ? 6 : 8), 0xFFFFFFFF);

			int rowStep = compact ? 15 : 19;
			int ry = py + (compact ? 18 : 22);
			int slowPct = Math.round((this.config.slowMoTickRate / 20.0F) * 100.0F);
			drawSettingRow(g, px + 14, ry, pw - 28, "Slow-Motion While Tuning",
					this.config.slowMoWhileTuning ? "ON (" + slowPct + "%)" : "OFF",
					this.config.slowMoWhileTuning ? 0xFF66E4FF : 0xFF9AA4B8, mouseX, mouseY, () -> {
						this.config.slowMoWhileTuning = !this.config.slowMoWhileTuning;
						this.config.save();
						if (this.config.slowMoWhileTuning) {
							MineRadio6Client.activateSlowMo(this.minecraft);
						} else {
							MineRadio6Client.restoreSlowMo(this.minecraft);
						}
					});
			ry += rowStep;
			drawSettingRow(g, px + 14, ry, pw - 28, "Now-Playing Toasts",
					this.config.showTrackToasts ? "ON" : "OFF",
					this.config.showTrackToasts ? 0xFF4ADE62 : 0xFF9AA4B8, mouseX, mouseY, () -> {
						this.config.showTrackToasts = !this.config.showTrackToasts;
						this.config.save();
					});
			ry += rowStep;
			drawSettingRow(g, px + 14, ry, pw - 28, "Cover Art & Station Logos",
					this.config.showSpotifyCoverArt ? "ON" : "OFF",
					this.config.showSpotifyCoverArt ? 0xFF1DB954 : 0xFF9AA4B8, mouseX, mouseY, () -> {
						this.config.showSpotifyCoverArt = !this.config.showSpotifyCoverArt;
						this.config.save();
					});
			ry += rowStep;
			drawSettingRow(g, px + 14, ry, pw - 28, "Silence Vanilla MC Music",
					this.config.duckVanillaMusic ? "ON" : "OFF",
					this.config.duckVanillaMusic ? 0xFF4ADE62 : 0xFF9AA4B8, mouseX, mouseY, () -> {
						this.config.duckVanillaMusic = !this.config.duckVanillaMusic;
						this.config.save();
					});
			ry += rowStep;
			drawSettingRow(g, px + 14, ry, pw - 28, "HUD Key Mode [R]",
					this.config.holdToOpen ? "Hold" : "Toggle",
					0xFF66E4FF, mouseX, mouseY, () -> {
						this.config.holdToOpen = !this.config.holdToOpen;
						this.config.save();
					});

			g.hLine(px + 14, px + pw - 14, py + (compact ? 97 : 119), 0x33FFFFFF);

			drawGhostButton(g, px + 14, py + (compact ? 101 : 124), 140, 16, "+ Add Custom Radio URL", 0xFF72F2C8, mouseX, mouseY, () -> {
				playClick();
				setDrawer(SubDrawer.ADD_STREAM);
			});

			int labelY = py + (compact ? 120 : 146);
			g.drawString(this.font, "Spotify Client ID", px + 14, labelY, 0xAA66F2A8);
			int devLinkW = textWidth("Get Client ID ↗") + 8;
			int devLinkX = px + pw - 14 - devLinkW;
			if (isHovered(mouseX, mouseY, devLinkX, labelY - 2, devLinkW, 12)) {
				this.pendingTooltip = "Open Spotify Developer Dashboard (Redirect URI: " + SpotifyProvider.redirectUri() + ")";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			drawGhostButton(g, devLinkX, labelY - 2, devLinkW, 12, "Get Client ID ↗", 0xFF66F2A8, mouseX, mouseY, () -> {
				playClick();
				openBrowserUrl("https://developer.spotify.com/dashboard");
				this.subtleStatus = "Opened Spotify Developer Dashboard";
				this.subtleStatusColor = 0xFF66F2A8;
			});

			// Show/hide mask toggle and clear-ID button beside the Client ID field
			int inputY = py + getSettingsInputOffsetY();
			int eyeX = px + pw - 14 - 42;
			int eyeY = inputY;
			boolean eyeHov = isHovered(mouseX, mouseY, eyeX, eyeY, 20, 18);
			g.fill(eyeX, eyeY, eyeX + 20, eyeY + 18, eyeHov ? 0x44FFFFFF : 0x28FFFFFF);
			drawBorder(g, eyeX, eyeY, 20, 18, this.revealSpotifyId ? 0xAA1DB954 : 0x44FFFFFF);
			drawEyeIcon(g, eyeX + 10, eyeY + 9, this.revealSpotifyId,
					this.revealSpotifyId ? 0xFF66F2A8 : (eyeHov ? 0xFFFFFFFF : 0xFFCBD4E1));
			if (eyeHov) {
				this.pendingTooltip = this.revealSpotifyId ? "Hide Spotify Client ID" : "Show Spotify Client ID";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			zone(eyeX, eyeY, 20, 18, () -> {
				playClick();
				this.revealSpotifyId = !this.revealSpotifyId;
			});

			int rmX = px + pw - 14 - 20;
			int rmY = inputY;
			boolean rmHov = isHovered(mouseX, mouseY, rmX, rmY, 20, 18);
			g.fill(rmX, rmY, rmX + 20, rmY + 18, rmHov ? 0x55F26464 : 0x28FFFFFF);
			drawBorder(g, rmX, rmY, 20, 18, rmHov ? 0xCCF26464 : 0x44FFFFFF);
			g.drawCenteredString(this.font, "×", rmX + 10, rmY + 5, rmHov ? 0xFFFF7A7A : 0xFFF26464);
			if (rmHov) {
				this.pendingTooltip = "Remove Spotify Client ID & Disconnect";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			zone(rmX, rmY, 20, 18, () -> {
				playClick();
				changeClientId("");
			});

			int btnBottomY = py + ph - (compact ? 20 : 24);
			if (!this.subtleStatus.isBlank() && !this.config.spotifyClientId.isBlank()) {
				String info = this.spotify.getStatusMessage();
				g.drawCenteredString(this.font, trim(info, pw - 208), px + pw / 2 - 22, btnBottomY + 4, this.subtleStatusColor);
				if (isHovered(mouseX, mouseY, px + 80, btnBottomY, pw - 202, 16)) {
					this.pendingTooltip = info;
					this.tooltipX = mouseX;
					this.tooltipY = mouseY;
				}
			}
			if (isHovered(mouseX, mouseY, px + pw - 118, btnBottomY, 104, 16)) {
				this.pendingTooltip = "Connect Spotify API for playlists (remote playback requires Spotify Premium)";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			drawGhostButton(g, px + pw - 118, btnBottomY, 104, 16, "Connect Spotify", 0xFF1DB954, mouseX, mouseY, () -> {
				playClick();
				applySettings();
				SpotifyProvider owner = this.spotify;
				String url = owner.startPkceLogin(this.config, () -> MineRadio6Client.spotifyLoggedIn(owner));
				if (url != null) {
					openBrowserUrl(url);
				}
				this.subtleStatus = this.spotify.getStatusMessage();
				this.subtleStatusColor = url == null ? 0xFFF0B84C : 0xFF66F2A8;
			});

			drawGhostButton(g, px + 14, btnBottomY, 62, 16, "Done", 0xFFFFFFFF, mouseX, mouseY, () -> {
				playClick();
				setDrawer(SubDrawer.NONE);
			});
		}
	}

	private void drawSettingRow(
			GuiGraphics g,
			int x,
			int y,
			int w,
			String label,
			String value,
			int valColor,
			int mouseX,
			int mouseY,
			Runnable onToggle
	) {
		g.drawString(this.font, label, x, y + 4, 0xDDE6ECF5);
		drawGhostButton(g, x + w - 72, y, 72, 16, value, valColor, mouseX, mouseY, () -> {
			playClick();
			onToggle.run();
		});
	}

	private void renderBottomRightStatusCard(GuiGraphics g) {
		int cw = 172;
		int ch = 48;
		int cx = vw() - cw - 16;
		int cy = vh() - ch - 28;

		g.fill(cx + cw - 26, cy - 7, cx + cw - 23, cy - 4, 0xFFFFFFFF);
		g.fill(cx + cw - 19, cy - 7, cx + cw - 16, cy - 4, 0x55FFFFFF);
		g.fill(cx + cw - 12, cy - 7, cx + cw - 9, cy - 4, 0x55FFFFFF);

		g.fill(cx, cy, cx + cw, cy + ch, 0x8A0D1016);
		g.hLine(cx, cx + cw - 1, cy, 0x33FFFFFF);

		long now = System.currentTimeMillis();
		if (now >= this.nextLabelUpdate) {
			this.nextLabelUpdate = now + 500;
			this.biome = getCurrentBiomeLabel();
			this.transport = getCurrentTransportLabel();
		}
		boolean spotifyActiveFallback = this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.OFF
				&& this.activeMode == RailMode.SPOTIFY
				&& this.spotify.isSpotifyPlaying();
		String sourceLabel = spotifyActiveFallback
				? "SPOTIFY"
				: (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.OFF ? "OFF" : this.audio.getCurrentSourceTag());
		int sourceCol = (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.PLAYING || spotifyActiveFallback)
				? 0xFF55E06E
				: (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.ERROR ? 0xFFF26464 : 0xFF9AA4B8);

		g.drawString(this.font, trim(this.biome, cw - 58), cx + 8, cy + 6, 0x99CBD4E1);
		if (MineRadio6Client.isSlowMoActive()) {
			String slo = "SLO-MO";
			g.drawString(this.font, slo, cx + cw - textWidth(slo) - 8, cy + 6, 0xFF66E4FF);
		}
		g.drawString(this.font, trim(this.transport, cw - 14), cx + 8, cy + 17, 0xFFFFFFFF);
		g.hLine(cx + 8, cx + cw - 8, cy + 30, 0x30FFFFFF);
		g.drawString(this.font, "SOURCE", cx + 8, cy + 35, 0x99CBD4E1);
		int sw = textWidth(sourceLabel);
		g.drawString(this.font, sourceLabel, cx + cw - sw - 8, cy + 35, sourceCol);
	}

	private void drawGhostButton(
			GuiGraphics g,
			int x,
			int y,
			int w,
			int h,
			String label,
			int textCol,
			int mouseX,
			int mouseY,
			Runnable action
	) {
		boolean hov = isHovered(mouseX, mouseY, x, y, w, h);
		if (hov) {
			g.fill(x, y, x + w, y + h, 0x3AFFFFFF);
		}
		g.drawCenteredString(this.font, label, x + w / 2, y + (h - 8) / 2, hov ? 0xFFFFFFFF : textCol);
		zone(x, y, w, h, action);
	}

	private void drawPillButton(
			GuiGraphics g,
			int x,
			int y,
			int w,
			int h,
			String label,
			int textCol,
			int bgCol,
			int hovBgCol,
			int mouseX,
			int mouseY,
			Runnable action
	) {
		boolean hov = isHovered(mouseX, mouseY, x, y, w, h);
		g.fill(x, y, x + w, y + h, hov ? hovBgCol : bgCol);
		drawBorder(g, x, y, w, h, hov ? 0x88FFFFFF : 0x2AFFFFFF);
		g.drawCenteredString(this.font, label, x + w / 2, y + (h - 8) / 2, hov ? 0xFFFFFFFF : textCol);
		zone(x, y, w, h, action);
	}

	private void adjustRadioVolume(float delta) {
		playClick();
		this.config.volume = Math.clamp(Math.round((this.config.volume + delta) * 100.0F) / 100.0F, 0.0F, 1.0F);
		this.config.save();
		this.audio.setVolume(this.config.volume);
	}

	private void runDiscoverTag(String tag) {
		playClick();
		this.activeGenreChip = tag;
		this.busyLoading = true;
		this.subtleStatus = "Loading " + tag + " stations...";
		this.subtleStatusColor = 0xFFF0B84C;
		long revision = ++this.searchRevision;
		this.radioBrowser.searchByTagAsync(tag).thenAccept(res -> handleDiscoverResult(res, revision));
	}

	private void runDiscoverSearch() {
		if (this.primaryInput == null || this.primaryInput.getValue().isBlank()) {
			return;
		}
		playClick();
		this.activeGenreChip = "";
		this.busyLoading = true;
		this.subtleStatus = "Searching live stations...";
		this.subtleStatusColor = 0xFFF0B84C;
		String query = this.primaryInput.getValue().trim();
		long revision = ++this.searchRevision;
		this.radioBrowser.searchByQueryAsync(query).thenAccept(res -> handleDiscoverResult(res, revision));
	}

	private void handleDiscoverResult(RadioBrowserProvider.SearchResult res, long revision) {
		if (this.minecraft != null) {
			this.minecraft.execute(() -> {
				if (revision != this.searchRevision || this.minecraft.screen != this) {
					return;
				}
				this.busyLoading = false;
				this.discoveredStations = res.stations();
				this.selectedDiscoverIdx = 0;
				this.discoverScroll = 0.0;
				saveSessionState();
				if (this.activeMode != RailMode.DISCOVER) {
					return;
				}
				if (res.stations().isEmpty()) {
					this.subtleStatus = res.hasError() ? res.errorMessage() : "No stations found.";
					this.subtleStatusColor = 0xFFF26464;
				} else {
					this.subtleStatus = res.stations().size() + " live stations — scroll wheel or click to play";
					this.subtleStatusColor = 0xFF55E06E;
				}
			});
		}
	}

	private String getCurrentTransportLabel() {
		Minecraft mc = this.minecraft;
		if (mc == null || mc.player == null) {
			return "MINECRAFT";
		}
		Entity vehicle = mc.player.getVehicle();
		if (vehicle != null) {
			return vehicle.getDisplayName().getString().toUpperCase();
		}
		if (mc.player.isFallFlying()) {
			return "ELYTRA FLIGHT";
		}
		if (mc.player.isUnderWater()) {
			return "SWIMMING";
		}
		return "ON FOOT";
	}

	private String getCurrentBiomeLabel() {
		Minecraft mc = this.minecraft;
		if (mc == null || mc.player == null || mc.level == null) {
			return "OVERWORLD";
		}
		try {
			var holder = mc.level.getBiome(mc.player.blockPosition());
			return holder.unwrapKey()
					.map(key -> key.location().getPath().replace('_', ' ').toUpperCase())
					.orElse("OVERWORLD");
		} catch (Exception e) {
			return "OVERWORLD";
		}
	}

	private int textWidth(String text) {
		Integer cached = this.textWidths.get(text);
		if (cached != null) {
			return cached;
		}
		if (this.textWidths.size() >= 256) {
			this.textWidths.clear();
		}
		int width = this.font.width(text);
		this.textWidths.put(text, width);
		return width;
	}

	private String upper(String text) {
		if (this.upperText.size() >= 128) {
			this.upperText.clear();
		}
		return this.upperText.computeIfAbsent(text, value -> value.toUpperCase(Locale.ROOT));
	}

	private String trim(String text, int maxW) {
		if (maxW <= 0) {
			return "";
		}
		if (textWidth(text) <= maxW) {
			return text;
		}
		FittedText cached = this.fittedText.get(text);
		if (cached == null || cached.width() != maxW) {
			if (this.fittedText.size() >= 128) {
				this.fittedText.clear();
			}
			cached = new FittedText(maxW, this.font.plainSubstrByWidth(text, Math.max(0, maxW - textWidth("..."))) + "...");
			this.fittedText.put(text, cached);
		}
		return cached.text();
	}

	private static void drawEyeIcon(GuiGraphics g, int cx, int cy, boolean open, int color) {
		// Draw eye visibility icon centered at (cx, cy)
		g.fill(cx - 3, cy - 3, cx + 3, cy - 2, color);
		g.fill(cx - 5, cy - 2, cx - 3, cy - 1, color);
		g.fill(cx + 3, cy - 2, cx + 5, cy - 1, color);
		g.fill(cx - 6, cy - 1, cx - 5, cy + 1, color);
		g.fill(cx + 5, cy - 1, cx + 6, cy + 1, color);
		g.fill(cx - 5, cy + 1, cx - 3, cy + 2, color);
		g.fill(cx + 3, cy + 1, cx + 5, cy + 2, color);
		g.fill(cx - 3, cy + 2, cx + 3, cy + 3, color);
		// Pupil
		g.fill(cx - 1, cy - 1, cx + 1, cy + 1, color);
		if (!open) {
			// Diagonal slash (eye-off)
			for (int d = -4; d <= 4; d++) {
				g.fill(cx + d, cy - d, cx + d + 1, cy - d + 1, color);
			}
		}
	}

	private static void drawBorder(GuiGraphics g, int x, int y, int w, int h, int color) {
		g.hLine(x, x + w - 1, y, color);
		g.hLine(x, x + w - 1, y + h - 1, color);
		g.vLine(x, y, y + h - 1, color);
		g.vLine(x + w - 1, y, y + h - 1, color);
	}

	private static boolean isHovered(int mx, int my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	private static void openBrowserUrl(String url) {
		try {
			switch (Util.getPlatform()) {
				case WINDOWS -> new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
				case OSX -> new ProcessBuilder("open", url).start();
				default -> new ProcessBuilder("xdg-open", url).start();
			}
		} catch (Exception e) {
			MineRadio6Client.LOGGER.warn("Failed to open browser URL: {}", e.getMessage());
		}
	}

	private void playClick() {
		if (this.minecraft != null) {
			this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.0F));
		}
	}

	@Override
	public boolean mouseClicked(double rawMx, double rawMy, int button) {
		float scale = getUiScale();
		double mx = rawMx / scale;
		double my = rawMy / scale;

		// Only focus text inputs when clicked directly
		if (button == 0) {
			if (this.primaryInput != null && this.primaryInput.isMouseOver(mx, my)) {
				activateTextInput(this.primaryInput);
				return this.primaryInput.mouseClicked(mx, my, button);
			}
			if (this.secondaryInput != null && this.secondaryInput.isMouseOver(mx, my)) {
				activateTextInput(this.secondaryInput);
				return this.secondaryInput.mouseClicked(mx, my, button);
			}
			deactivateTextInputs();
			for (int i = this.zoneCount - 1; i >= 0; i--) {
				ClickZone zone = this.clickZones.get(i);
				if (zone.contains(mx, my)) {
					this.clickX = mx;
					this.clickY = my;
					zone.action.run();
					return true;
				}
			}
		}
		return false;
	}

	@Override
	public boolean mouseDragged(double rawMx, double rawMy, int button, double dx, double dy) {
		if (this.draggingVolume && button == 0) {
			applyVolumeFromMouseX(rawMx / getUiScale(), this.activeVolIsSpotify, false);
			return true;
		}
		if (this.draggingScroll != ScrollTarget.NONE && button == 0) {
			applyScrollFromMouseY(rawMy / getUiScale(), this.draggingScroll);
			return true;
		}
		return super.mouseDragged(rawMx, rawMy, button, dx, dy);
	}

	@Override
	public boolean mouseReleased(double rawMx, double rawMy, int button) {
		if (this.draggingVolume) {
			this.draggingVolume = false;
			applyVolumeFromMouseX(rawMx / getUiScale(), this.activeVolIsSpotify, true);
			return true;
		}
		if (this.draggingScroll != ScrollTarget.NONE) {
			this.draggingScroll = ScrollTarget.NONE;
			return true;
		}
		return super.mouseReleased(rawMx, rawMy, button);
	}

	@Override
	public boolean charTyped(char codePoint, int modifiers) {
		if (!isTypingInTextBox()) {
			return false;
		}
		return super.charTyped(codePoint, modifiers);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (scrollY == 0 || isTypingInTextBox()) {
			return false;
		}
		if (this.activeDrawer == SubDrawer.NONE) {
			int smx = (int) (mouseX / getUiScale());
			int smy = (int) (mouseY / getUiScale());
			// Scroll the Discover list when hovering over it instead of cycling the wheel
			if (this.activeMode == RailMode.DISCOVER
					&& this.discoverListW > 0
					&& isHovered(smx, smy, this.discoverListX, this.discoverListY, this.discoverListW, this.discoverListH)) {
				if (this.discoverMaxScroll > 0.5) {
					this.discoverScroll = Math.clamp(this.discoverScroll - scrollY * 24.0, 0.0, this.discoverMaxScroll);
				}
				return true;
			}
			// Scroll the Favorites list when hovering over the Favorites panel
			if (this.activeMode == RailMode.FAVORITES
					&& this.favoritesListW > 0
					&& isHovered(smx, smy, this.favoritesListX, this.favoritesListY, this.favoritesListW, this.favoritesListH)) {
				if (this.favoritesMaxScroll > 0.5) {
					this.favoritesScroll = Math.clamp(this.favoritesScroll - scrollY * 24.0, 0.0, this.favoritesMaxScroll);
				}
				return true;
			}
			// Scroll the Spotify Songs list when hovering over the Spotify playlist panel
			if (this.activeMode == RailMode.SPOTIFY
					&& this.spotifyListW > 0
					&& isHovered(smx, smy, this.spotifyListX, this.spotifyListY, this.spotifyListW, this.spotifyListH)) {
				if (this.spotifyTrackMaxScroll > 0.5) {
					this.spotifyTrackScroll = Math.clamp(this.spotifyTrackScroll - scrollY * 24.0, 0.0, this.spotifyTrackMaxScroll);
				}
				return true;
			}
			stepActiveCarousel(scrollY > 0 ? -1 : 1);
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		if (isInDrawer() && keyCode == InputConstants.KEY_ESCAPE) {
			setDrawer(SubDrawer.NONE);
			return true;
		}
		if (isTypingInTextBox()) {
			if ((keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER)
					&& this.activeMode == RailMode.DISCOVER && this.activeDrawer == SubDrawer.NONE) {
				runDiscoverSearch();
				deactivateTextInputs();
				return true;
			}
			if (keyCode == InputConstants.KEY_ESCAPE) {
				deactivateTextInputs();
				return true;
			}
			return super.keyPressed(keyCode, scanCode, modifiers);
		}

		int key = keyCode;
		if (isInDrawer() && !MineRadio6Client.matchesOpenRadioKey(keyCode, scanCode)) {
			return false;
		}
		int quick = MineRadio6Client.quickStep(keyCode, scanCode);
		if (quick != 0) {
			if (this.activeMode == RailMode.SPOTIFY) {
				skipSpotify(quick);
			} else {
				stepActiveCarousel(quick);
			}
			return true;
		}
		// Movement keys (WASD, Space, Shift, Ctrl) remain unbound so the player can keep moving
		if (key == InputConstants.KEY_Q || key == InputConstants.KEY_LEFT) {
			stepActiveCarousel(-1);
			return true;
		}
		if (key == InputConstants.KEY_E || key == InputConstants.KEY_RIGHT) {
			stepActiveCarousel(1);
			return true;
		}
		if (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) {
			int step = key == InputConstants.KEY_UP ? -1 : 1;
			switchMode(MODES[Math.floorMod(this.activeMode.ordinal() + step, MODES.length)]);
			return true;
		}
		if (key == InputConstants.KEY_X || MineRadio6Client.matchesPower(keyCode, scanCode)) {
			this.power.run();
			return true;
		}
		if (key == InputConstants.KEY_ESCAPE) {
			onClose();
			return true;
		}
		if (MineRadio6Client.matchesOpenRadioKey(keyCode, scanCode)) {
			// In Hold mode, releasing the HUD key closes the screen (ignore key press/repeat)
			if (this.config.holdToOpen) {
				return true;
			}
			// In Toggle mode, wait for the opening key press to be released before closing on next press
			if (this.openKeyReleasedSinceOpen && System.currentTimeMillis() - this.openedAtMs >= 140L) {
				onClose();
			}
			return true;
		}
		return false;
	}
}
