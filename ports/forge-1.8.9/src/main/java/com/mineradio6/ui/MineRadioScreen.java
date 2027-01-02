package com.mineradio6.ui;

import com.mineradio6.MineRadio6Client;
import com.mineradio6.audio.RadioAudioEngine;
import com.mineradio6.config.MineRadioConfig;
import com.mineradio6.config.RadioStation;
import com.mineradio6.provider.RadioBrowserProvider;
import com.mineradio6.provider.SpotifyProvider;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Live Radio HUD screen for Minecraft 1.8.9 (Forge).
 */
public final class MineRadioScreen extends GuiScreen {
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

	private static final class ClickZone {
		final int x, y, w, h;
		final Runnable action;

		ClickZone(int x, int y, int w, int h, Runnable action) {
			this.x = x;
			this.y = y;
			this.w = w;
			this.h = h;
			this.action = action;
		}

		boolean contains(int mx, int my) {
			return mx >= x && mx < x + w && my >= y && my < y + h;
		}
	}

	private static final class CarouselItem {
		final RadioStation station;
		final String countryCode;
		final String countryName;
		final String artworkUrl;

		CarouselItem(RadioStation station, String countryCode, String countryName, String artworkUrl) {
			this.station = station;
			this.countryCode = countryCode != null ? countryCode : "";
			this.countryName = countryName != null ? countryName : "";
			this.artworkUrl = artworkUrl != null ? artworkUrl : "";
		}
	}

	private final class HintTextField extends GuiTextField {
		private final String hint;
		private final boolean maskable;

		HintTextField(int id, FontRenderer font, int x, int y, int w, int h, String hint, boolean maskable) {
			super(id, font, x, y, w, h);
			this.hint = hint;
			this.maskable = maskable;
		}

		boolean isMouseOver(int mx, int my) {
			return mx >= this.xPosition && mx < this.xPosition + this.width
					&& my >= this.yPosition && my < this.yPosition + this.height;
		}

		@Override
		public void drawTextBox() {
			if (this.maskable && !revealSpotifyId && !getText().isEmpty()) {
				String real = getText();
				int cur = getCursorPosition();
				int sel = getSelectionEnd();
				StringBuilder stars = new StringBuilder(real.length());
				for (int i = 0; i < real.length(); i++) {
					stars.append('*');
				}
				setText(stars.toString());
				setCursorPosition(cur);
				setSelectionPos(sel);
				super.drawTextBox();
				setText(real);
				setCursorPosition(cur);
				setSelectionPos(sel);
			} else {
				super.drawTextBox();
			}
			if (getText().isEmpty() && !isFocused() && this.hint != null && !this.hint.isEmpty()) {
				GuiDraw.drawText(fontRendererObj, trim(this.hint, this.width - 10),
						this.xPosition + 4, this.yPosition + (this.height - 8) / 2, 0xFF707888);
			}
		}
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
	private final SpotifyProvider spotify;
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
	private long lastSpotifyPollMs = 0L;
	private enum ScrollTarget {
		NONE,
		DISCOVER,
		FAVORITES,
		SPOTIFY
	}

	private String loadingSpotifyPlaylistId = "";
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
	private int spotifyTrackTop = 0;
	private int spotifyTrackViewportH = 0;
	private int spotifyThumbH = 18;
	private ScrollTarget draggingScroll = ScrollTarget.NONE;
	private int clickY = 0;
	private double spotifyTrackScroll = 0.0;
	private double spotifyTrackMaxScroll = 0.0;
	private int spotifyListX = 0;
	private int spotifyListY = 0;
	private int spotifyListW = 0;
	private int spotifyListH = 0;

	private int activeVolTrackX = 0;
	private int activeVolTrackW = 0;
	private boolean activeVolIsSpotify = false;
	private boolean draggingVolume = false;
	private long lastDragSpotifySendMs = 0L;

	private String subtleStatus = "";
	private int subtleStatusColor = 0xFFB8C0CF;
	private boolean busyLoading = false;

	private String pendingTooltip = null;
	private int tooltipX = 0;
	private int tooltipY = 0;

	private HintTextField primaryInput;
	private HintTextField secondaryInput;
	private boolean textInputActivated = false;
	private boolean revealSpotifyId = false;

	private final long openedAtMs = System.currentTimeMillis();
	private boolean openKeyReleasedSinceOpen = false;
	private final List<ClickZone> clickZones = new ArrayList<ClickZone>();

	public MineRadioScreen(
			MineRadioConfig config,
			RadioAudioEngine audio,
			RadioBrowserProvider radioBrowser,
			SpotifyProvider spotify
	) {
		this.config = config;
		this.audio = audio;
		this.radioBrowser = radioBrowser;
		this.spotify = spotify;
		this.session = MineRadio6Client.getSessionState();
		this.activeMode = this.session.activeMode;
		this.selectedRadioIdx = config.lastStationIndex;
		this.selectedFavoriteIdx = this.session.selectedFavoriteIdx;
		this.selectedDiscoverIdx = this.session.selectedDiscoverIdx;
		this.selectedSpotifyIdx = this.session.selectedSpotifyIdx;
		this.discoveredStations = new ArrayList<RadioBrowserProvider.DiscoveredStation>(this.session.discoveredStations);
		this.spotifyPlaylists = new ArrayList<SpotifyProvider.SpotifyPlaylist>(this.session.spotifyPlaylists);
		this.activeGenreChip = this.session.activeGenreChip;
	}

	private void saveSessionState() {
		this.session.activeMode = this.activeMode;
		this.session.selectedFavoriteIdx = this.selectedFavoriteIdx;
		this.session.selectedDiscoverIdx = this.selectedDiscoverIdx;
		this.session.selectedSpotifyIdx = this.selectedSpotifyIdx;
		this.session.discoveredStations = new ArrayList<RadioBrowserProvider.DiscoveredStation>(this.discoveredStations);
		this.session.spotifyPlaylists = new ArrayList<SpotifyProvider.SpotifyPlaylist>(this.spotifyPlaylists);
		this.session.activeGenreChip = this.activeGenreChip;
		if (this.activeMode == RailMode.DISCOVER && this.activeDrawer == SubDrawer.NONE && this.primaryInput != null) {
			this.session.lastSearchQuery = this.primaryInput.getText();
		}
	}

	@Override
	public void onGuiClosed() {
		Keyboard.enableRepeatEvents(false);
		saveSessionState();
		super.onGuiClosed();
	}

	@Override
	public boolean doesGuiPauseGame() {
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
		}
		if (this.secondaryInput != null) {
			this.secondaryInput.setFocused(false);
		}
	}

	private void activateTextInput(HintTextField target) {
		this.textInputActivated = true;
		if (this.primaryInput != null) {
			this.primaryInput.setFocused(this.primaryInput == target);
		}
		if (this.secondaryInput != null) {
			this.secondaryInput.setFocused(this.secondaryInput == target);
		}
	}

	private float getUiScale() {
		if (this.width >= 760 && this.height >= 410) {
			return 1.0F;
		}
		double rawScale = Math.min(this.width / 740.0, this.height / 410.0);
		double guiScale = this.mc != null ? new ScaledResolution(this.mc).getScaleFactor() : 2.0;
		if (guiScale >= 3.0) {
			double targetPhysical = Math.max(1.0, Math.floor(guiScale * rawScale));
			if (targetPhysical < 2.0 && this.width * (guiScale / 2.0) >= 640.0 && this.height * (guiScale / 2.0) >= 350.0) {
				targetPhysical = 2.0;
			}
			float snapped = (float) (targetPhysical / guiScale);
			if (snapped >= 0.45F && snapped < 1.0F) {
				return snapped;
			}
		}
		return (float) Math.max(0.50, Math.min(1.0, rawScale));
	}

	private int vw() {
		return Math.round(this.width / getUiScale());
	}

	private int vh() {
		return Math.round(this.height / getUiScale());
	}

	private boolean isCompactHeight() {
		return vh() < 320;
	}

	private int getTopY() {
		return isCompactHeight() ? 8 : 18;
	}

	private int getActiveTileSize() {
		if (vw() < 460) { return 52; }
		if (vw() < 560) { return 58; }
		return 68;
	}

	private int getSideTileSize() {
		if (vw() < 460) { return 40; }
		if (vw() < 560) { return 46; }
		return 54;
	}

	private int getTileGap() {
		return vw() < 560 ? 5 : 8;
	}

	private int getMaxVisibleSlots(int count) {
		if (vw() < 430) { return count >= 3 ? 1 : 0; }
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
		return getTopY() + getActiveTileSize() + (isCompactHeight() ? 4 : 8);
	}

	private int getVolumeY() {
		return getNowPlayingY() + (isCompactHeight() ? 48 : 58);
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
		if (this.activeDrawer != SubDrawer.NONE) { return true; }
		if (this.activeMode == RailMode.FAVORITES || this.activeMode == RailMode.DISCOVER) { return true; }
		return this.activeMode == RailMode.SPOTIFY && this.spotify.isConnected(this.config);
	}

	private boolean shouldShowBottomRightCard() {
		int cw = 172;
		int cardLeft = vw() - cw - 16;
		if (!hasBottomPanelOpen()) { return vw() >= 320; }
		int pw = Math.min(368, vw() - 32);
		int panelRight = (vw() + pw) / 2;
		return panelRight + 8 < cardLeft;
	}

	private void rebuildInputWidgets() {
		this.primaryInput = null;
		this.secondaryInput = null;
		this.textInputActivated = false;

		if (this.activeDrawer == SubDrawer.ADD_STREAM) {
			int pw = Math.min(340, vw() - 28);
			int px = (vw() - pw) / 2;
			int py = getAddStreamDrawerY();
			int w = pw - 28;
			this.primaryInput = new HintTextField(1, this.fontRendererObj, px + 14, py + 36, w, 18, "e.g. MY LO-FI FM", false);
			this.primaryInput.setMaxStringLength(36);
			this.secondaryInput = new HintTextField(2, this.fontRendererObj, px + 14, py + 72, w, 18, "https://... (Icecast / MP3 URL)", false);
			this.secondaryInput.setMaxStringLength(256);
			activateTextInput(this.primaryInput);
		} else if (this.activeDrawer == SubDrawer.SETTINGS) {
			int pw = Math.min(340, vw() - 28);
			int px = (vw() - pw) / 2;
			int py = getSettingsDrawerY();
			int w = pw - 28 - 44;
			this.revealSpotifyId = false;
			this.primaryInput = new HintTextField(3, this.fontRendererObj, px + 14, py + getSettingsInputOffsetY(), w, 18, "Click to enter optional Spotify Client ID", true);
			this.primaryInput.setMaxStringLength(80);
			this.primaryInput.setText(this.config.spotifyClientId);
			this.primaryInput.setFocused(false);
		} else if (this.activeMode == RailMode.DISCOVER) {
			int pw = Math.min(360, vw() - 32);
			int px = (vw() - pw) / 2;
			this.primaryInput = new HintTextField(4, this.fontRendererObj, px + 8, getDiscoverSearchY(), pw - 70, 18, "Click here to search 60,000+ live stations...", false);
			this.primaryInput.setMaxStringLength(80);
			this.primaryInput.setText(this.session.lastSearchQuery != null ? this.session.lastSearchQuery : "");
			this.primaryInput.setFocused(false);
		}
	}

	@Override
	public void initGui() {
		super.initGui();
		Keyboard.enableRepeatEvents(true);
		rebuildInputWidgets();
		if (this.activeMode == RailMode.DISCOVER && this.discoveredStations.isEmpty() && !this.busyLoading) {
			runDiscoverTag("lofi");
		}
		if (this.spotify.isConnected(this.config)) {
			this.spotify.fetchDevicesAsync(this.config);
			if (this.spotifyPlaylists.isEmpty()) {
				refreshSpotifyPlaylists();
			} else {
				ensureSelectedSpotifyTracksLoaded();
			}
			pollSpotifyNowPlaying();
		} else if (this.activeMode == RailMode.SPOTIFY || "SPOTIFY".equals(this.audio.getCurrentSourceTag())) {
			pollSpotifyNowPlaying();
		}
	}

	@Override
	public void updateScreen() {
		super.updateScreen();
		if (this.primaryInput != null) {
			this.primaryInput.updateCursorCounter();
		}
		if (this.secondaryInput != null) {
			this.secondaryInput.updateCursorCounter();
		}
	}

	private void refreshSpotifyPlaylists() {
		this.spotify.fetchPlaylistsAsync(this.config).thenAccept(list -> {
			if (this.mc != null) {
				this.mc.addScheduledTask(() -> {
					this.spotifyPlaylists = list;
					saveSessionState();
					ensureSelectedSpotifyTracksLoaded();
				});
			}
		});
	}

	private void ensureSelectedSpotifyTracksLoaded() {
		if (!this.spotify.isConnected(this.config) || this.spotifyPlaylists.isEmpty()) {
			return;
		}
		int idx = Math.floorMod(this.selectedSpotifyIdx, this.spotifyPlaylists.size());
		SpotifyProvider.SpotifyPlaylist pl = this.spotifyPlaylists.get(idx);
		if (isBlank(pl.id()) || this.session.spotifyTracksCache.containsKey(pl.id())
				|| pl.id().equals(this.loadingSpotifyPlaylistId)) {
			return;
		}
		this.loadingSpotifyPlaylistId = pl.id();
		this.spotify.fetchPlaylistTracksAsync(this.config, pl.id()).thenAccept(tracks -> {
			if (this.mc != null) {
				this.mc.addScheduledTask(() -> {
					this.session.spotifyTracksCache.put(pl.id(), tracks);
					if (pl.id().equals(this.loadingSpotifyPlaylistId)) {
						this.loadingSpotifyPlaylistId = "";
					}
				});
			}
		});
	}

	private void pollSpotifyNowPlaying() {
		this.lastSpotifyPollMs = System.currentTimeMillis();
		if (this.audio.isLiveRadioStreaming()) {
			return;
		}
		this.spotify.fetchCurrentlyPlayingAsync(this.config).thenAccept(MineRadio6Client::syncSpotifyFromNowPlaying);
	}

	private List<CarouselItem> getActiveCarouselItems() {
		List<CarouselItem> items = new ArrayList<CarouselItem>();
		if (this.activeMode == RailMode.SPOTIFY) {
			if (!this.spotifyPlaylists.isEmpty()) {
				for (SpotifyProvider.SpotifyPlaylist pl : this.spotifyPlaylists) {
					items.add(new CarouselItem(pl.toWheelTile(), "", "", pl.imageUrl()));
				}
			} else if (!this.spotify.isConnected(this.config) && this.spotify.isLocalSpotifyDetected()) {
				SpotifyProvider.NowPlaying np = this.spotify.getLastLocalNowPlaying();
				String title = np != null && !isBlank(np.title()) ? np.title() : "SPOTIFY DESKTOP";
				String art = np != null ? np.imageUrl() : "";
				RadioStation localTile = new RadioStation("sp_local_free", "SPOTIFY", title, "SPOTIFY", "PC", "",
						0xFF1DB954, 0xFF0D3B20, 0xFF9BF0B5, art);
				items.add(new CarouselItem(localTile, "", "", art));
			}
			return items;
		}
		if (this.activeMode == RailMode.DISCOVER) {
			for (RadioBrowserProvider.DiscoveredStation d : this.discoveredStations) {
				items.add(new CarouselItem(d.toRadioStation(), d.countryCode(), d.countryName(), d.safeImageUrl()));
			}
			return items;
		}
		if (this.activeMode == RailMode.FAVORITES) {
			for (RadioStation st : this.config.customStations) {
				items.add(new CarouselItem(st, "", "", st.safeImageUrl()));
			}
			return items;
		}
		for (RadioStation st : this.config.getAllStations()) {
			items.add(new CarouselItem(st, "", "", st.safeImageUrl()));
		}
		return items;
	}

	private int getActiveCarouselIndex(int size) {
		if (size <= 0) {
			return 0;
		}
		if (this.activeMode == RailMode.SPOTIFY) {
			this.selectedSpotifyIdx = Math.floorMod(this.selectedSpotifyIdx, size);
			return this.selectedSpotifyIdx;
		}
		if (this.activeMode == RailMode.DISCOVER) {
			this.selectedDiscoverIdx = Math.floorMod(this.selectedDiscoverIdx, size);
			return this.selectedDiscoverIdx;
		}
		if (this.activeMode == RailMode.FAVORITES) {
			this.selectedFavoriteIdx = Math.floorMod(this.selectedFavoriteIdx, size);
			return this.selectedFavoriteIdx;
		}
		this.selectedRadioIdx = Math.floorMod(this.selectedRadioIdx, size);
		return this.selectedRadioIdx;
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
				playSpotifyPlaylist(this.spotifyPlaylists.get(wrapped));
			} else if (this.spotify.isLocalSpotifyDetected()) {
				if (this.audio.isLiveRadioStreaming()) {
					this.audio.stop();
				}
				MineRadio6Client.markSpotifyAction();
				this.spotify.togglePlayPauseAsync(this.config).thenRun(this::delayedSpotifyPoll);
			}
		} else if (this.activeMode == RailMode.DISCOVER) {
			this.selectedDiscoverIdx = wrapped;
			MineRadio6Client.playLiveStationExclusive(chosen.station, "DISCOVER");
			this.subtleStatus = "Tuning into " + chosen.station.name() + "...";
			this.subtleStatusColor = 0xFF66E4FF;
		} else if (this.activeMode == RailMode.FAVORITES) {
			this.selectedFavoriteIdx = wrapped;
			MineRadio6Client.playLiveStationExclusive(chosen.station, "FAVORITES");
		} else {
			this.selectedRadioIdx = wrapped;
			this.config.lastStationIndex = wrapped;
			this.config.save();
			MineRadio6Client.playLiveStationExclusive(chosen.station, "LIVE RADIO");
		}
		saveSessionState();
	}

	private void stepActiveCarousel(int delta) {
		if (this.activeMode == RailMode.SPOTIFY
				&& this.spotifyPlaylists.isEmpty()
				&& this.spotify.isLocalSpotifyDetected()) {
			playClick();
			final String prevTitle = this.audio.getCurrentTitle();
			if (this.audio.isLiveRadioStreaming()) {
				this.audio.stop();
			}
			MineRadio6Client.markSpotifyAction();
			CompletableFuture<Boolean> action = delta > 0
					? this.spotify.nextTrackAsync(this.config)
					: this.spotify.previousTrackAsync(this.config);
			action.thenRun(() -> delayedSpotifyTrackChangePoll(prevTitle));
			return;
		}
		List<CarouselItem> items = getActiveCarouselItems();
		if (items.isEmpty()) {
			return;
		}
		selectAndPlayActiveCarousel(getActiveCarouselIndex(items.size()) + delta);
	}

	@Override
	public void drawScreen(int mouseX, int mouseY, float partialTicks) {
		if (!this.openKeyReleasedSinceOpen && !MineRadio6Client.isOpenRadioKeyPhysicallyDown()) {
			this.openKeyReleasedSinceOpen = true;
		}

		GuiDraw.fillGradient(0, 0, this.width, this.height / 2 + 24, 0xB406080C, 0x3606080C);
		GuiDraw.fillGradient(0, this.height / 2 + 24, this.width, this.height, 0x3606080C, 0x8A06080C);

		float uiScale = getUiScale();
		mouseX = Math.round(mouseX / uiScale);
		mouseY = Math.round(mouseY / uiScale);
		GlStateManager.pushMatrix();
		if (uiScale != 1.0F) {
			GlStateManager.scale(uiScale, uiScale, 1.0F);
		}
		try {
		this.clickZones.clear();
		this.pendingTooltip = null;
		int centerX = vw() / 2;
		int topY = getTopY();

		List<CarouselItem> carouselItems = getActiveCarouselItems();
		int activeIdx = getActiveCarouselIndex(carouselItems.size());

		if ((this.activeMode == RailMode.SPOTIFY || "SPOTIFY".equals(this.audio.getCurrentSourceTag()))
				&& System.currentTimeMillis() - this.lastSpotifyPollMs > 3500L) {
			pollSpotifyNowPlaying();
		}

		int sideOffset = getSideAnchorOffset(carouselItems.size());
		renderTopRightGear(mouseX, mouseY);
		renderTopCarousel(carouselItems, activeIdx, centerX, topY, mouseX, mouseY);
		renderLeftModeRail(centerX - sideOffset, topY + 2, mouseX, mouseY);
		renderRightControls(carouselItems, activeIdx, centerX + sideOffset, topY, mouseX, mouseY);
		renderNowPlayingCenter(carouselItems, activeIdx, centerX, getNowPlayingY(), mouseX, mouseY);

		int volY = getVolumeY();
		if (this.activeDrawer != SubDrawer.NONE) {
			renderCleanDrawer(mouseX, mouseY);
		} else if (this.activeMode == RailMode.RADIO) {
			renderMinimalVolumeStrip(centerX, volY, mouseX, mouseY);
		} else if (this.activeMode == RailMode.FAVORITES) {
			renderMinimalVolumeStrip(centerX, volY, mouseX, mouseY);
			renderCleanFavoritesList(mouseX, mouseY);
		} else if (this.activeMode == RailMode.DISCOVER) {
			renderMinimalVolumeStrip(centerX, volY, mouseX, mouseY);
			renderCleanDiscoverPanel(mouseX, mouseY);
		} else if (this.activeMode == RailMode.SPOTIFY) {
			renderCleanSpotifyPanel(centerX, mouseX, mouseY);
		}

		boolean showCard = shouldShowBottomRightCard();
		if (showCard) {
			renderBottomRightStatusCard();
		}
		int hintMaxW = showCard ? (vw() - 172 - 36) : (vw() - 28);
		GuiDraw.drawText(this.fontRendererObj,
				trim("WASD Move  |  Scroll / Q E  |  Up/Down Mode  |  X Off  |  R Close", hintMaxW),
				14, vh() - (isCompactHeight() ? 13 : 18), 0x77FFFFFF);

		if (this.primaryInput != null) {
			this.primaryInput.drawTextBox();
		}
		if (this.secondaryInput != null) {
			this.secondaryInput.drawTextBox();
		}

		if (this.pendingTooltip != null && !isBlank(this.pendingTooltip)) {
			renderHoverTooltip(this.pendingTooltip, this.tooltipX, this.tooltipY);
		}
		} finally {
			GlStateManager.popMatrix();
		}

		super.drawScreen(mouseX, mouseY, partialTicks);
	}

	private void renderTopRightGear(int mouseX, int mouseY) {
		int size = 20;
		int gx = vw() - size - 14;
		int gy = 14;
		boolean active = this.activeDrawer == SubDrawer.SETTINGS;
		boolean hov = isHovered(mouseX, mouseY, gx, gy, size, size);
		GuiDraw.fill(gx, gy, gx + size, gy + size, active ? 0xCCFFFFFF : (hov ? 0x66FFFFFF : 0x440D1016));
		GuiDraw.drawCenteredText(this.fontRendererObj, "*", gx + size / 2, gy + 6, active ? 0xFF10131A : 0xE0FFFFFF);
		if (hov) {
			this.pendingTooltip = "Settings";
			this.tooltipX = mouseX;
			this.tooltipY = mouseY;
		}
		this.clickZones.add(new ClickZone(gx, gy, size, size, () -> {
			playClick();
			this.activeDrawer = this.activeDrawer == SubDrawer.SETTINGS ? SubDrawer.NONE : SubDrawer.SETTINGS;
			rebuildInputWidgets();
		}));
	}

	private void renderLeftModeRail(int rightAnchorX, int topY, int mouseX, int mouseY) {
		RailMode[] modes = RailMode.values();
		int spacing = isCompactHeight() ? 14 : 17;
		int railX = rightAnchorX - 10;

		GuiDraw.vLine(railX, topY + 6, topY + (modes.length - 1) * spacing + 6, 0x66D8DCE6);

		for (int i = 0; i < modes.length; i++) {
			final RailMode mode = modes[i];
			int ny = topY + i * spacing;
			boolean active = this.activeMode == mode;
			int labelW = this.fontRendererObj.getStringWidth(mode.label);
			int hitX = railX - labelW - 18;
			int hitW = labelW + 26;
			boolean hovered = isHovered(mouseX, mouseY, hitX, ny - 2, hitW, 16);

			if (active) {
				GuiDraw.fill(railX - 5, ny + 1, railX + 6, ny + 12, 0xFFFFFFFF);
				GuiDraw.fill(railX - 3, ny + 3, railX + 4, ny + 10, 0xFF12161E);
				GuiDraw.fill(railX - 1, ny + 5, railX + 2, ny + 8, 0xFFFFFFFF);
			} else {
				GuiDraw.fill(railX - 2, ny + 4, railX + 3, ny + 9, hovered ? 0xFFFFFFFF : 0x99CFD6E0);
			}

			int textCol = active ? 0xFFFFFFFF : (hovered ? 0xFFE6ECF5 : 0x88AEB6C4);
			GuiDraw.drawText(this.fontRendererObj, mode.label, railX - labelW - 11, ny + 3, textCol);

			this.clickZones.add(new ClickZone(hitX, ny - 2, hitW, 16, () -> {
				playClick();
				this.activeMode = mode;
				this.activeDrawer = SubDrawer.NONE;
				this.subtleStatus = "";
				rebuildInputWidgets();
				saveSessionState();
				if (mode == RailMode.DISCOVER && this.discoveredStations.isEmpty() && !this.busyLoading) {
					runDiscoverTag("lofi");
				} else if (mode == RailMode.SPOTIFY) {
					pollSpotifyNowPlaying();
				}
			}));
		}
	}

	private void renderTopCarousel(List<CarouselItem> items, int activeIdx, int centerX, int topY, int mouseX, int mouseY) {
		int count = items.size();
		if (count == 0) {
			int size = getActiveTileSize();
			int tileX = centerX - size / 2;
			GuiDraw.fill(tileX, topY, tileX + size, topY + size, 0x660D1017);
			GuiDraw.drawBorder(tileX, topY, size, size, this.activeMode == RailMode.SPOTIFY ? 0x881DB954 : 0x55FFFFFF);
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
			GuiDraw.drawCenteredText(this.fontRendererObj, topTxt, centerX, topY + size / 2 - 10,
					this.activeMode == RailMode.SPOTIFY ? 0xFF1DB954 : 0xAAB8C0CF);
			GuiDraw.drawCenteredText(this.fontRendererObj, botTxt, centerX, topY + size / 2 + 2, 0x889AA4B8);
			return;
		}

		int sideSize = getSideTileSize();
		int activeSize = getActiveTileSize();
		int gap = getTileGap();
		int maxSlot = getMaxVisibleSlots(count);
		int arrowY = topY + (activeSize - 8) / 2;

		int leftArrowX = centerX - (activeSize / 2) - (sideSize + gap) * maxSlot - 14;
		boolean leftHov = isHovered(mouseX, mouseY, leftArrowX - 4, arrowY - 8, 16, 24);
		GuiDraw.drawCenteredText(this.fontRendererObj, "<", leftArrowX + 4, arrowY, leftHov ? 0xFFFFFFFF : 0xA8D0D8E4);
		this.clickZones.add(new ClickZone(leftArrowX - 4, arrowY - 8, 16, 24, () -> stepActiveCarousel(-1)));

		int rightArrowX = centerX + (activeSize / 2) + (sideSize + gap) * maxSlot + 6;
		boolean rightHov = isHovered(mouseX, mouseY, rightArrowX - 4, arrowY - 8, 16, 24);
		GuiDraw.drawCenteredText(this.fontRendererObj, ">", rightArrowX + 4, arrowY, rightHov ? 0xFFFFFFFF : 0xA8D0D8E4);
		this.clickZones.add(new ClickZone(rightArrowX - 4, arrowY - 8, 16, 24, () -> stepActiveCarousel(1)));

		for (int slot = -maxSlot; slot <= maxSlot; slot++) {
			final int idx = Math.floorMod(activeIdx + slot, count);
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

			drawCarouselTile(item, tileX, tileY, size, isCenter, hovered, mouseX, mouseY);

			this.clickZones.add(new ClickZone(tileX, tileY, size, size, () -> {
				this.activeDrawer = SubDrawer.NONE;
				if (this.activeMode == RailMode.SPOTIFY && idx == this.selectedSpotifyIdx
						&& (this.spotify.isSpotifyPlaying() || "SPOTIFY".equals(this.audio.getCurrentSourceTag()))) {
					playClick();
					if (this.audio.isLiveRadioStreaming()) { this.audio.stop(); }
					if (this.spotify.isSpotifyPlaying()) {
						MineRadio6Client.markSpotifyPaused();
						this.audio.stop();
						this.spotify.pauseAsync(this.config).thenRun(this::delayedSpotifyPoll);
					} else {
						MineRadio6Client.markSpotifyAction();
						this.spotify.resumeAsync(this.config).thenRun(this::delayedSpotifyPoll);
					}
					return;
				}
				selectAndPlayActiveCarousel(idx);
			}));
		}
	}

	private void drawCarouselTile(CarouselItem item, int x, int y, int size, boolean active, boolean hovered, int mouseX, int mouseY) {
		RadioStation station = item.station;
		if (active) {
			GuiDraw.fill(x - 2, y + 3, x + size + 2, y + size + 4, 0x55000000);
		}
		boolean drewArt = this.config.showSpotifyCoverArt
				&& !isBlank(item.artworkUrl)
				&& CoverArtCache.drawCover(item.artworkUrl, x, y, size, 0xFFFFFFFF);

		if (drewArt) {
			GuiDraw.fillGradient(x, y + size - 18, x + size, y + size, 0x00000000, 0xAA000000);
			if (hovered && !active) {
				this.pendingTooltip = station.name();
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
		} else {
			GuiDraw.fillGradient(x, y, x + size, y + size, station.colorTop(), station.colorBottom());
			GuiDraw.fill(x + 3, y + size / 2 - 2, x + size - 3, y + size / 2 + 1, 0x28FFFFFF);
			GuiDraw.fill(x + 4, y + 4, x + size - 4, y + 6, 0x3CFFFFFF);

			int midX = x + size / 2;
			int topTextY = y + size / 2 - 9;
			int botTextY = y + size / 2 + 3;
			GuiDraw.drawCenteredText(this.fontRendererObj, station.badgeTop(), midX, topTextY, 0xFFFFFFFF);
			GuiDraw.drawCenteredText(this.fontRendererObj, station.badgeBottom(), midX, botTextY, station.accentColor());
		}

		if (!isBlank(item.countryCode)) {
			int fx = x + size - PixelFlagRenderer.FLAG_W - 4;
			int fy = y + 5;
			PixelFlagRenderer.drawFlag(item.countryCode, fx, fy);
			if (isHovered(mouseX, mouseY, fx - 1, fy - 1, PixelFlagRenderer.FLAG_W + 2, PixelFlagRenderer.FLAG_H + 2)) {
				this.pendingTooltip = PixelFlagRenderer.getFullCountryName(item.countryCode, item.countryName);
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
				GuiDraw.fill(bx, y + size - 4 - barH, bx + 3, y + size - 4, barCol);
			}
		}

		if (!active && !hovered) {
			GuiDraw.fill(x, y, x + size, y + size, 0x4607090E);
		}
		if (active && hovered
				&& this.activeMode == RailMode.SPOTIFY
				&& (this.spotify.isConnected(this.config) || this.spotify.isLocalSpotifyDetected())) {
			GuiDraw.fill(x, y, x + size, y + size, 0x6606080C);
			int cx = x + size / 2;
			int cy = y + size / 2;
			GuiDraw.fill(cx - 10, cy - 10, cx + 10, cy + 10, 0xCC0D1016);
			GuiDraw.drawBorder(cx - 10, cy - 10, 20, 20, 0xCC1DB954);
			if (this.spotify.isSpotifyPlaying()) {
				GuiDraw.fill(cx - 4, cy - 5, cx - 1, cy + 5, 0xFFFFFFFF);
				GuiDraw.fill(cx + 2, cy - 5, cx + 5, cy + 5, 0xFFFFFFFF);
			} else {
				for (int i = 0; i < 6; i++) {
					GuiDraw.fill(cx - 3 + i, cy - 5 + i, cx - 2 + i, cy + 6 - i, 0xFF1DB954);
				}
			}
		}
		if (active) {
			GuiDraw.drawBorder(x - 1, y - 1, size + 2, size + 2, 0xFFFFFFFF);
			GuiDraw.drawBorder(x, y, size, size, 0xFFFFFFFF);
		} else if (hovered) {
			GuiDraw.drawBorder(x, y, size, size, 0xCCFFFFFF);
		}
	}

	private void renderRightControls(final List<CarouselItem> items, final int activeIdx, int x, int topY, int mouseX, int mouseY) {
		boolean spotifyTab = this.activeMode == RailMode.SPOTIFY;
		boolean freeSpotifyDetected = spotifyTab
				&& !this.spotify.isConnected(this.config)
				&& this.spotify.isLocalSpotifyDetected();

		boolean playing = this.audio.isPlayingOrConnecting()
				|| (!this.audio.isLiveRadioStreaming()
						&& spotifyTab
						&& this.spotify.isSpotifyPlaying());
		String label = spotifyTab
				? (playing ? "PAUSE" : "PLAY")
				: (playing ? "TURN OFF" : "TURN ON");
		int powerY = freeSpotifyDetected
				? topY + (isCompactHeight() ? 4 : 6)
				: topY + Math.max(12, getActiveTileSize() / 2 - 9);
		int pillW = this.fontRendererObj.getStringWidth(label) + 26;
		int pillH = 18;
		boolean hovered = isHovered(mouseX, mouseY, x, powerY, pillW, pillH);

		GuiDraw.fill(x + 2, powerY + 3, x + 14, powerY + 15, hovered ? 0xFFFFFFFF : 0xD8E8EEF6);
		GuiDraw.drawCenteredText(this.fontRendererObj, "X", x + 8, powerY + 5, 0xFF12161E);
		GuiDraw.drawText(this.fontRendererObj, label, x + 19, powerY + 5, hovered ? 0xFFFFFFFF : (playing ? 0xFFE8EEF6 : 0xFF66EE88));

		this.clickZones.add(new ClickZone(x, powerY, pillW, pillH, () -> {
			playClick();
			togglePower(items, activeIdx);
		}));

		if (freeSpotifyDetected) {
			int step = isCompactHeight() ? 16 : 19;

			int refY = powerY + step;
			int refW = this.fontRendererObj.getStringWidth("REFRESH") + 26;
			boolean refHov = isHovered(mouseX, mouseY, x, refY, refW, pillH);
			GuiDraw.fill(x + 2, refY + 3, x + 14, refY + 15, refHov ? 0xFF4ADE62 : 0xAA1DB954);
			GuiDraw.drawCenteredText(this.fontRendererObj, "R", x + 8, refY + 5, 0xFF0A140D);
			GuiDraw.drawText(this.fontRendererObj, "REFRESH", x + 19, refY + 5, refHov ? 0xFFFFFFFF : 0xFF66F2A8);
			if (refHov) {
				this.pendingTooltip = "Refresh & reconnect Spotify Desktop";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			this.clickZones.add(new ClickZone(x, refY, refW, pillH, () -> {
				playClick();
				refreshSpotifyBridge();
			}));

			int apiY = refY + step;
			int apiW = this.fontRendererObj.getStringWidth("API") + 26;
			boolean apiHov = isHovered(mouseX, mouseY, x, apiY, apiW, pillH);
			GuiDraw.fill(x + 2, apiY + 3, x + 14, apiY + 15, apiHov ? 0xCCFFFFFF : 0x44AEB6C4);
			GuiDraw.drawCenteredText(this.fontRendererObj, "*", x + 8, apiY + 5, apiHov ? 0xFF12161E : 0xDDE6ECF5);
			GuiDraw.drawText(this.fontRendererObj, "API", x + 19, apiY + 5, apiHov ? 0xFFFFFFFF : 0x99AEB6C4);
			if (apiHov) {
				this.pendingTooltip = "Playlists on wheel via API (remote playback requires Spotify Premium)";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			this.clickZones.add(new ClickZone(x, apiY, apiW, pillH, () -> {
				playClick();
				this.activeDrawer = SubDrawer.SETTINGS;
				rebuildInputWidgets();
			}));
		}
	}

	private void refreshSpotifyBridge() {
		this.lastSpotifyPollMs = System.currentTimeMillis();
		MineRadio6Client.clearSpotifySyncGuards();
		this.subtleStatus = "Refreshing Spotify...";
		this.subtleStatusColor = 0xFF1DB954;
		this.spotify.refreshSpotifyAsync(this.config).thenAccept(np -> {
			if (!this.audio.isLiveRadioStreaming()) {
				MineRadio6Client.syncSpotifyFromNowPlaying(np);
			}
			if (this.mc != null) {
				this.mc.addScheduledTask(() -> {
					if (np != null) {
						this.subtleStatus = np.playing() ? "Synced: " + np.title() : "Spotify detected (paused)";
						this.subtleStatusColor = 0xFF4ADE62;
					} else if (this.spotify.isLocalSpotifyDetected()) {
						this.subtleStatus = "Spotify Desktop ready";
						this.subtleStatusColor = 0xFF4ADE62;
					} else {
						this.subtleStatus = "Open Spotify Desktop & play a song";
						this.subtleStatusColor = 0xFFF0B84C;
					}
				});
			}
		});
	}

	private void disconnectSpotifyToFreeMode() {
		if ("SPOTIFY".equals(this.audio.getCurrentSourceTag())) {
			this.audio.stop();
		}
		this.config.spotifyClientId = "";
		this.config.spotifyRefreshToken = "";
		this.config.save();
		this.spotify.disconnect();
		this.spotifyPlaylists = new ArrayList<SpotifyProvider.SpotifyPlaylist>();
		this.session.spotifyPlaylists = new ArrayList<SpotifyProvider.SpotifyPlaylist>();
		this.session.spotifyTracksCache.clear();
		this.selectedSpotifyIdx = 0;
		this.session.selectedSpotifyIdx = 0;
		this.spotifyTrackScroll = 0.0;
		this.revealSpotifyId = false;
		if (this.primaryInput != null && this.activeDrawer == SubDrawer.SETTINGS) {
			this.primaryInput.setText("");
		}
		refreshSpotifyBridge();
	}

	private void togglePower(List<CarouselItem> items, int activeIdx) {
		boolean playing = this.audio.isPlayingOrConnecting()
				|| (!this.audio.isLiveRadioStreaming()
						&& this.activeMode == RailMode.SPOTIFY
						&& this.spotify.isSpotifyPlaying());
		if (playing) {
			MineRadio6Client.stopAllAudio();
			return;
		}
		if (this.activeMode == RailMode.SPOTIFY && this.spotify.isAnySpotifyAvailable(this.config)) {
			if (this.audio.isLiveRadioStreaming()) {
				this.audio.stop();
			}
			MineRadio6Client.markSpotifyAction();
			if (!items.isEmpty() && !this.spotifyPlaylists.isEmpty()) {
				selectAndPlayActiveCarousel(activeIdx);
			} else {
				this.spotify.resumeAsync(this.config).thenRun(this::delayedSpotifyPoll);
			}
		} else if (!items.isEmpty()) {
			selectAndPlayActiveCarousel(activeIdx);
		}
	}

	private void renderNowPlayingCenter(List<CarouselItem> items, int activeIdx, int centerX, int y, int mouseX, int mouseY) {
		int count = items.size();
		if (count > 0) {
			int barW = 104;
			int barX = centerX - barW / 2;
			int barY = y + 4;

			GuiDraw.fill(barX - 24, y, barX - 8, y + 11, 0xD8EEF2F8);
			GuiDraw.drawCenteredText(this.fontRendererObj, "Q", barX - 16, y + 2, 0xFF12151C);
			this.clickZones.add(new ClickZone(barX - 26, y - 2, 20, 15, () -> stepActiveCarousel(-1)));

			GuiDraw.fill(barX + barW + 8, y, barX + barW + 24, y + 11, 0xD8EEF2F8);
			GuiDraw.drawCenteredText(this.fontRendererObj, "E", barX + barW + 16, y + 2, 0xFF12151C);
			this.clickZones.add(new ClickZone(barX + barW + 6, y - 2, 20, 15, () -> stepActiveCarousel(1)));

			boolean singleFreeTrack = count == 1
					&& this.activeMode == RailMode.SPOTIFY
					&& !this.spotify.isConnected(this.config)
					&& this.spotify.isLocalSpotifyDetected();
			if (singleFreeTrack) {
				GuiDraw.drawCenteredText(this.fontRendererObj, "PREV  |  NEXT", centerX, y + 2, 0x77CBD4E1);
			} else {
				GuiDraw.fill(barX, barY + 1, barX + barW, barY + 3, 0x48FFFFFF);
				int thumbW = Math.max(14, barW / count);
				int thumbX = count <= 1 ? barX : barX + (int) ((barW - thumbW) * (activeIdx / (double) (count - 1)));
				GuiDraw.fill(thumbX, barY, thumbX + thumbW, barY + 4, 0xFFFFFFFF);
			}
		}

		if (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.OFF
				&& this.activeMode == RailMode.SPOTIFY
				&& !this.audio.isLiveRadioStreaming()
				&& this.spotify.isSpotifyPlaying()) {
			SpotifyProvider.NowPlaying cachedNp = this.spotify.getLastLocalNowPlaying();
			if (cachedNp != null && cachedNp.playing()) {
				MineRadio6Client.syncSpotifyFromNowPlaying(cachedNp);
			}
		}
		String line1;
		String line2;
		String line3;
		if (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.OFF) {
			if (this.activeMode == RailMode.SPOTIFY && this.spotify.isLocalSpotifyDetected()) {
				SpotifyProvider.NowPlaying np = this.spotify.getLastLocalNowPlaying();
				String npTitle = np != null && !isBlank(np.title()) ? np.title() : "PAUSED";
				String album = this.spotify.getLastLocalAlbum();
				line1 = (!isBlank(album) && !album.equalsIgnoreCase(npTitle)) ? album : "SPOTIFY";
				line2 = npTitle;
				line3 = np != null && !isBlank(np.artist()) ? (np.playing() ? np.artist() : np.artist() + " - PAUSED") : "CLICK PLAY OR PRESS X";
			} else if (count == 0) {
				line1 = this.activeMode == RailMode.FAVORITES ? "FAVORITES EMPTY"
						: (this.activeMode == RailMode.SPOTIFY ? "SPOTIFY" : "DISCOVER");
				line2 = this.activeMode == RailMode.FAVORITES ? "PIN STATIONS FROM DISCOVER"
						: (this.activeMode == RailMode.SPOTIFY ? "OPEN SPOTIFY DESKTOP" : "SELECT A GENRE BELOW");
				line3 = "";
			} else {
				RadioStation selected = items.get(activeIdx).station;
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
		GuiDraw.drawCenteredText(this.fontRendererObj, trim(line1.toUpperCase(), maxW), centerX, y + (compact ? 14 : 18), 0xFFFFFFFF);
		GuiDraw.drawCenteredText(this.fontRendererObj, trim(line2.toUpperCase(), maxW), centerX, y + (compact ? 25 : 31), 0xFFE4E9F2);
		GuiDraw.drawCenteredText(this.fontRendererObj, trim(line3.toUpperCase(), maxW), centerX, y + (compact ? 36 : 43), 0xA8C5CEDE);
	}

	private void renderMinimalVolumeStrip(int centerX, int y, final int mouseX, int mouseY) {
		final boolean spotifyPlayingHere = "SPOTIFY".equals(this.audio.getCurrentSourceTag())
				&& this.audio.isPlayingOrConnecting()
				&& this.spotify.isAnySpotifyAvailable(this.config);

		float currentVol = spotifyPlayingHere ? this.spotify.getDeviceVolume01() : this.audio.getVolume();
		int pct = spotifyPlayingHere ? this.spotify.getDeviceVolumePercent() : Math.round(currentVol * 100.0F);
		int fillCol = spotifyPlayingHere ? 0xFF1DB954 : 0xEEFFFFFF;

		int stripW = 176;
		int sx = centerX - stripW / 2;

		drawGhostButton(sx, y, 16, 14, "-", 0xCCFFFFFF, mouseX, mouseY, () -> {
			if (spotifyPlayingHere) { adjustSpotifyVolume(-5); } else { adjustRadioVolume(-0.05F); }
		});

		int trackX = sx + 22;
		int trackW = 104;
		int trackY = y + 6;
		this.activeVolTrackX = trackX;
		this.activeVolTrackW = trackW;
		this.activeVolIsSpotify = spotifyPlayingHere;

		GuiDraw.fill(trackX, trackY, trackX + trackW, trackY + 2, 0x3CFFFFFF);
		int filled = (int) Math.round(trackW * clampF(currentVol, 0.0F, 1.0F));
		GuiDraw.fill(trackX, trackY, trackX + filled, trackY + 2, fillCol);
		GuiDraw.fill(trackX + filled - 2, trackY - 2, trackX + filled + 2, trackY + 4, 0xFFFFFFFF);

		this.clickZones.add(new ClickZone(trackX - 2, y, trackW + 4, 14, () -> {
			applyVolumeFromMouseX(mouseX, spotifyPlayingHere, true);
			this.draggingVolume = true;
			playClick();
		}));

		drawGhostButton(trackX + trackW + 6, y, 16, 14, "+", 0xCCFFFFFF, mouseX, mouseY, () -> {
			if (spotifyPlayingHere) { adjustSpotifyVolume(5); } else { adjustRadioVolume(0.05F); }
		});

		GuiDraw.drawText(this.fontRendererObj, pct + "%", trackX + trackW + 26, y + 3, spotifyPlayingHere ? 0xFF66F2A8 : 0xCCFFFFFF);

		if (this.activeMode == RailMode.RADIO && this.config.isCustomStationIndex(this.selectedRadioIdx)) {
			drawGhostButton(sx + stripW + 8, y, 50, 14, "x Unpin", 0xFFF26464, mouseX, mouseY, () -> {
				playClick();
				this.config.removeCustomStationByCombinedIndex(this.selectedRadioIdx);
				this.selectedRadioIdx = Math.max(0, this.selectedRadioIdx - 1);
				this.audio.stop();
			});
		}
	}

	private void renderCleanFavoritesList(int mouseX, int mouseY) {
		int pw = Math.min(360, vw() - 32);
		int px = (vw() - pw) / 2;
		int py = getPanelY();
		int maxH = Math.min(186, vh() - py - (isCompactHeight() ? 20 : 30));
		if (maxH < 54) { return; }

		GuiDraw.fill(px, py, px + pw, py + maxH, 0x8A0B0E14);
		GuiDraw.hLine(px, px + pw - 1, py, 0x55FFFFFF);
		GuiDraw.drawText(this.fontRendererObj, "PINNED LIVE STATIONS", px + 10, py + 7, 0xDDFFFFFF);

		drawGhostButton(px + pw - 58, py + 4, 52, 14, "+ URL", 0xFF72F2C8, mouseX, mouseY, () -> {
			playClick();
			this.activeDrawer = SubDrawer.ADD_STREAM;
			rebuildInputWidgets();
		});

		int rowY = py + 24;
		int rowH = 22;
		int maxRows = Math.max(2, (maxH - 40) / (rowH + 2));
		int rendered = 0;

		for (int i = 0; i < this.config.customStations.size() && rendered < maxRows; i++) {
			final int customIdx = i;
			RadioStation st = this.config.customStations.get(i);
			boolean selected = this.selectedFavoriteIdx == i;
			boolean hov = isHovered(mouseX, mouseY, px + 6, rowY, pw - 12, rowH);
			GuiDraw.fill(px + 6, rowY, px + pw - 6, rowY + rowH, selected ? 0x44FFFFFF : (hov ? 0x33FFFFFF : 0x22000000));
			GuiDraw.fill(px + 6, rowY + 3, px + 8, rowY + rowH - 3, st.accentColor());

			int favTextX = px + 15;
			if (this.config.showSpotifyCoverArt && !isBlank(st.safeImageUrl())) {
				if (CoverArtCache.drawCover(st.safeImageUrl(), px + 11, rowY + 3, 16, 0xFFFFFFFF)) {
					favTextX = px + 33;
				}
			}
			GuiDraw.drawText(this.fontRendererObj, trim(st.name(), (px + pw - 34) - favTextX), favTextX, rowY + 7,
					(selected || hov) ? 0xFFFFFFFF : 0xDDE2E7F0);

			int delX = px + pw - 24;
			boolean delHov = isHovered(mouseX, mouseY, delX, rowY + 3, 16, 16);
			GuiDraw.drawCenteredText(this.fontRendererObj, "x", delX + 8, rowY + 7, delHov ? 0xFFFF6B6B : 0x88AEB6C4);
			this.clickZones.add(new ClickZone(delX, rowY + 2, 16, 18, () -> {
				playClick();
				this.config.removeCustomStation(customIdx);
			}));
			this.clickZones.add(new ClickZone(px + 6, rowY, pw - 34, rowH, () -> selectAndPlayActiveCarousel(customIdx)));

			rowY += rowH + 2;
			rendered++;
		}

		if (rendered == 0) {
			GuiDraw.drawCenteredText(this.fontRendererObj, "Pin stations from DISCOVER (+) or click '+ URL' above.",
					px + pw / 2, py + maxH / 2 - 4, 0x99CBD4E1);
		}
		if (!isBlank(this.subtleStatus)) {
			GuiDraw.drawText(this.fontRendererObj, trim(this.subtleStatus, pw - 16), px + 10, py + maxH - 13, this.subtleStatusColor);
		}
	}

	private void renderCleanSpotifyPanel(int centerX, final int mouseX, int mouseY) {
		int pw = Math.min(368, vw() - 32);
		int px = (vw() - pw) / 2;
		boolean connected = this.spotify.isConnected(this.config);
		boolean localDetected = this.spotify.isLocalSpotifyDetected();
		int baseCtrlY = getVolumeY();

		if (!connected) {
			this.spotifyListX = 0;
			this.spotifyListY = 0;
			this.spotifyListW = 0;
			this.spotifyListH = 0;

			if (localDetected) {
				int volY = baseCtrlY;
				int stripW = 176;
				int sx = centerX - stripW / 2;

				drawGhostButton(sx, volY, 16, 14, "-", 0xCCFFFFFF, mouseX, mouseY, () -> adjustSpotifyVolume(-5));
				int trackX = sx + 22;
				int trackW = 104;
				int trackY = volY + 6;
				this.activeVolTrackX = trackX;
				this.activeVolTrackW = trackW;
				this.activeVolIsSpotify = true;

				int spVolPct = this.spotify.getDeviceVolumePercent();
				GuiDraw.fill(trackX, trackY, trackX + trackW, trackY + 2, 0x3CFFFFFF);
				int filled = (int) Math.round(trackW * (spVolPct / 100.0));
				GuiDraw.fill(trackX, trackY, trackX + filled, trackY + 2, 0xFF1DB954);
				GuiDraw.fill(trackX + filled - 2, trackY - 2, trackX + filled + 2, trackY + 4, 0xFFFFFFFF);
				this.clickZones.add(new ClickZone(trackX - 2, volY, trackW + 4, 14, () -> {
					applyVolumeFromMouseX(mouseX, true, true);
					this.draggingVolume = true;
					playClick();
				}));
				drawGhostButton(trackX + trackW + 6, volY, 16, 14, "+", 0xCCFFFFFF, mouseX, mouseY, () -> adjustSpotifyVolume(5));
				GuiDraw.drawText(this.fontRendererObj, spVolPct + "%", trackX + trackW + 26, volY + 3, 0xFF66F2A8);

				if (!isBlank(this.subtleStatus)) {
					GuiDraw.drawCenteredText(this.fontRendererObj, trim(this.subtleStatus, 320), centerX, volY + 20, this.subtleStatusColor);
				}
			} else {
				GuiDraw.drawCenteredText(this.fontRendererObj, "Open Spotify Desktop to control playback - no login required.", centerX, baseCtrlY + 4, 0xCCE2E7F0);
				int btnW = 114;
				int gap = 8;
				int bx = centerX - (btnW * 2 + gap) / 2;
				int btnY = baseCtrlY + 20;
				drawGhostButton(bx, btnY, btnW, 18, "Refresh Spotify", 0xFF1DB954, mouseX, mouseY, () -> {
					playClick();
					refreshSpotifyBridge();
				});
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
				drawGhostButton(bx + btnW + gap, btnY, btnW, 18, "Connect API", 0xCCFFFFFF, mouseX, mouseY, () -> {
					playClick();
					this.activeDrawer = SubDrawer.SETTINGS;
					rebuildInputWidgets();
				});
				if (!isBlank(this.subtleStatus)) {
					GuiDraw.drawCenteredText(this.fontRendererObj, trim(this.subtleStatus, 320), centerX, btnY + 24, this.subtleStatusColor);
				}
			}
			return;
		}

		// Connected OAuth Mode
		boolean freeControls = this.spotify.isPremiumRequired();
		int ctrlY = baseCtrlY;
		int ctrlW = 336;
		int cx = centerX - ctrlW / 2;

		if (freeControls) {
			int devW = 104;
			boolean devHov = isHovered(mouseX, mouseY, cx, ctrlY, devW, 14);
			GuiDraw.fill(cx, ctrlY, cx + devW, ctrlY + 14, devHov ? 0x3A1DB954 : 0x26000000);
			GuiDraw.drawCenteredText(this.fontRendererObj, "PC: Spotify", cx + devW / 2, ctrlY + 3, 0xFF66F2A8);

			int trX = cx + devW + 6;
			drawGhostButton(trX, ctrlY, 20, 14, "<<", 0xEEFFFFFF, mouseX, mouseY, () -> {
				playClick();
				final String prevTitle = this.audio.getCurrentTitle();
				if (this.audio.isLiveRadioStreaming()) { this.audio.stop(); }
				MineRadio6Client.markSpotifyAction();
				this.spotify.previousTrackAsync(this.config).thenRun(() -> delayedSpotifyTrackChangePoll(prevTitle));
			});
			drawGhostButton(trX + 22, ctrlY, 22, 14, this.spotify.isSpotifyPlaying() ? "||" : ">",
					0xFF1DB954, mouseX, mouseY, () -> {
						playClick();
						if (this.audio.isLiveRadioStreaming()) { this.audio.stop(); }
						if (this.spotify.isSpotifyPlaying()) {
							MineRadio6Client.markSpotifyPaused();
							this.audio.stop();
							this.spotify.pauseAsync(this.config).thenRun(this::delayedSpotifyPoll);
						} else {
							MineRadio6Client.markSpotifyAction();
							this.spotify.resumeAsync(this.config).thenRun(this::delayedSpotifyPoll);
						}
					});
			drawGhostButton(trX + 46, ctrlY, 20, 14, ">>", 0xEEFFFFFF, mouseX, mouseY, () -> {
				playClick();
				final String prevTitle = this.audio.getCurrentTitle();
				if (this.audio.isLiveRadioStreaming()) { this.audio.stop(); }
				MineRadio6Client.markSpotifyAction();
				this.spotify.nextTrackAsync(this.config).thenRun(() -> delayedSpotifyTrackChangePoll(prevTitle));
			});

			int volX = trX + 72;
			drawGhostButton(volX, ctrlY, 14, 14, "-", 0xCCFFFFFF, mouseX, mouseY, () -> adjustSpotifyVolume(-5));
			int trackX = volX + 18;
			int trackW = 74;
			this.activeVolTrackX = trackX;
			this.activeVolTrackW = trackW;
			this.activeVolIsSpotify = true;

			int spVolPct = this.spotify.getDeviceVolumePercent();
			GuiDraw.fill(trackX, ctrlY + 6, trackX + trackW, ctrlY + 8, 0x3CFFFFFF);
			int filled = (int) Math.round(trackW * (spVolPct / 100.0));
			GuiDraw.fill(trackX, ctrlY + 6, trackX + filled, ctrlY + 8, 0xFF1DB954);
			GuiDraw.fill(trackX + filled - 2, ctrlY + 4, trackX + filled + 2, ctrlY + 10, 0xFFFFFFFF);
			this.clickZones.add(new ClickZone(trackX - 2, ctrlY, trackW + 4, 14, () -> {
				applyVolumeFromMouseX(mouseX, true, true);
				this.draggingVolume = true;
				playClick();
			}));
			drawGhostButton(trackX + trackW + 4, ctrlY, 14, 14, "+", 0xCCFFFFFF, mouseX, mouseY, () -> adjustSpotifyVolume(5));
			GuiDraw.drawText(this.fontRendererObj, spVolPct + "%", trackX + trackW + 22, ctrlY + 3, 0xFF66F2A8);
		} else {
			String devLabel = this.spotify.getActiveDeviceLabel();
			if (isBlank(devLabel)) { devLabel = "PC: Checking..."; }
			int devW = 118;
			boolean devIsPc = this.spotify.isActiveDeviceComputer();
			int devColor = devIsPc ? 0xFF66F2A8 : 0xFFF0B84C;
			boolean devHov = isHovered(mouseX, mouseY, cx, ctrlY, devW, 14);
			GuiDraw.fill(cx, ctrlY, cx + devW, ctrlY + 14, devHov ? 0x3AFFFFFF : 0x26000000);
			GuiDraw.drawCenteredText(this.fontRendererObj, trim(devLabel, devW - 8), cx + devW / 2, ctrlY + 3, devHov ? 0xFFFFFFFF : devColor);
			this.clickZones.add(new ClickZone(cx, ctrlY, devW, 14, () -> {
				playClick();
				this.subtleStatus = "Switching Spotify device...";
				this.subtleStatusColor = 0xFF1DB954;
				this.spotify.cycleTargetDeviceAsync(this.config).thenAccept(dev -> {
					if (this.mc != null) {
						this.mc.addScheduledTask(() -> {
							this.subtleStatus = this.spotify.getStatusMessage();
							this.subtleStatusColor = dev != null ? 0xFF4ADE62 : 0xFFF0B84C;
						});
					}
				});
			}));

			drawGhostButton(cx + devW + 6, ctrlY, 50, 14, this.spotify.isShuffleEnabled() ? "SHUF ON" : "SHUF",
					this.spotify.isShuffleEnabled() ? 0xFF1DB954 : 0xAAAEB6C4, mouseX, mouseY, () -> {
						playClick();
						this.spotify.toggleShuffleAsync(this.config);
					});

			int volX = cx + devW + 62;
			drawGhostButton(volX, ctrlY, 14, 14, "-", 0xCCFFFFFF, mouseX, mouseY, () -> adjustSpotifyVolume(-5));
			int trackX = volX + 18;
			int trackW = 78;
			this.activeVolTrackX = trackX;
			this.activeVolTrackW = trackW;
			this.activeVolIsSpotify = true;

			int spVolPct = this.spotify.getDeviceVolumePercent();
			GuiDraw.fill(trackX, ctrlY + 6, trackX + trackW, ctrlY + 8, 0x3CFFFFFF);
			int filled = (int) Math.round(trackW * (spVolPct / 100.0));
			GuiDraw.fill(trackX, ctrlY + 6, trackX + filled, ctrlY + 8, 0xFF1DB954);
			GuiDraw.fill(trackX + filled - 2, ctrlY + 4, trackX + filled + 2, ctrlY + 10, 0xFFFFFFFF);
			this.clickZones.add(new ClickZone(trackX - 2, ctrlY, trackW + 4, 14, () -> {
				applyVolumeFromMouseX(mouseX, true, true);
				this.draggingVolume = true;
				playClick();
			}));
			drawGhostButton(trackX + trackW + 4, ctrlY, 14, 14, "+", 0xCCFFFFFF, mouseX, mouseY, () -> adjustSpotifyVolume(5));
			GuiDraw.drawText(this.fontRendererObj, spVolPct + "%", trackX + trackW + 22, ctrlY + 3, 0xFF66F2A8);
		}

		int py = getPanelY();
		int maxH = Math.min(186, vh() - py - (isCompactHeight() ? 20 : 30));
		if (maxH < 54) { return; }
		this.spotifyListX = px;
		this.spotifyListY = py;
		this.spotifyListW = pw;
		this.spotifyListH = maxH;

		GuiDraw.fill(px, py, px + pw, py + maxH, 0x8A0B0E14);
		GuiDraw.hLine(px, px + pw - 1, py, 0xAA1DB954);

		SpotifyProvider.SpotifyPlaylist activePl = !this.spotifyPlaylists.isEmpty()
				? this.spotifyPlaylists.get(Math.floorMod(this.selectedSpotifyIdx, this.spotifyPlaylists.size()))
				: null;

		String headerText = activePl != null
				? activePl.name().toUpperCase() + (activePl.trackCount() > 0 ? " - " + activePl.trackCount() + " SONGS" : "")
				: "SPOTIFY";
		GuiDraw.drawText(this.fontRendererObj, trim(headerText, pw - 74), px + 10, py + 7, 0xFF1DB954);

		drawGhostButton(px + pw - 62, py + 4, 56, 14, "Sync", 0xAAFFFFFF, mouseX, mouseY, () -> {
			playClick();
			this.session.spotifyTracksCache.clear();
			this.subtleStatus = "Syncing Spotify...";
			this.subtleStatusColor = 0xFF1DB954;
			this.spotify.fetchDevicesAsync(this.config);
			refreshSpotifyPlaylists();
			pollSpotifyNowPlaying();
		});

		if (activePl == null) {
			GuiDraw.drawCenteredText(this.fontRendererObj, "Loading your Spotify playlists...", px + pw / 2, py + maxH / 2 - 4, 0x99CBD4E1);
			return;
		}

		ensureSelectedSpotifyTracksLoaded();
		List<SpotifyProvider.SpotifyTrack> tracks = this.session.spotifyTracksCache.get(activePl.id());

		int listTop = py + 23;
		int listBottom = py + maxH - 16;
		int viewportH = Math.max(24, listBottom - listTop);

		if (tracks == null) {
			GuiDraw.drawCenteredText(this.fontRendererObj, "Loading songs in " + activePl.name() + "...", px + pw / 2, listTop + viewportH / 2 - 4, 0x99CBD4E1);
		} else if (tracks.isEmpty()) {
			GuiDraw.drawCenteredText(this.fontRendererObj, "No songs found in this playlist.", px + pw / 2, listTop + viewportH / 2 - 4, 0x99CBD4E1);
		} else {
			int rowH = 22;
			int rowGap = 2;
			int totalH = tracks.size() * (rowH + rowGap) - rowGap;
			this.spotifyTrackMaxScroll = Math.max(0.0, totalH - viewportH);
			this.spotifyTrackScroll = clampD(this.spotifyTrackScroll, 0.0, this.spotifyTrackMaxScroll);

			GuiDraw.enableScissor(px + 1, listTop, px + pw - 1, listBottom, getUiScale());
			int drawY = listTop - (int) Math.round(this.spotifyTrackScroll);
			String nowTitle = this.audio.getCurrentTitle();

			for (int i = 0; i < tracks.size(); i++) {
				final SpotifyProvider.SpotifyTrack track = tracks.get(i);
				int ry = drawY + i * (rowH + rowGap);
				if (ry + rowH >= listTop && ry <= listBottom) {
					boolean inClip = mouseY >= listTop && mouseY <= listBottom;
					boolean hov = inClip && isHovered(mouseX, mouseY, px + 6, ry, pw - 18, rowH);
					boolean isNowPlaying = "SPOTIFY".equals(this.audio.getCurrentSourceTag())
							&& !isBlank(nowTitle) && track.title().equalsIgnoreCase(nowTitle);

					GuiDraw.fill(px + 6, ry, px + pw - 12, ry + rowH,
							isNowPlaying ? 0x441DB954 : (hov ? 0x33FFFFFF : 0x22000000));
					GuiDraw.fill(px + 6, ry + 3, px + 8, ry + rowH - 3,
							isNowPlaying ? 0xFF1DB954 : (hov ? 0xFFFFFFFF : 0x661DB954));

					String dur = track.formattedDuration();
					int durW = this.fontRendererObj.getStringWidth(dur);
					int textX = px + 14;
					if (this.config.showSpotifyCoverArt) {
						int tx = px + 11;
						int ty = ry + 3;
						if (!CoverArtCache.drawCover(track.imageUrl(), tx, ty, 16, 0xFFFFFFFF)) {
							GuiDraw.fill(tx, ty, tx + 16, ty + 16, 0x551DB954);
						}
						textX = tx + 22;
					}
					String label = (i + 1) + ". " + track.title() + (isBlank(track.artist()) ? "" : " - " + track.artist());
					GuiDraw.drawText(this.fontRendererObj, trim(label, (px + pw - 20 - durW) - textX), textX, ry + 7,
							isNowPlaying ? 0xFF66F2A8 : (hov ? 0xFFFFFFFF : 0xDDE2E7F0));
					if (!dur.isEmpty()) {
						GuiDraw.drawText(this.fontRendererObj, dur, px + pw - 16 - durW, ry + 7, 0x88AEB6C4);
					}

					if (inClip) {
						final SpotifyProvider.SpotifyPlaylist plRef = activePl;
						int clipTop = Math.max(listTop, ry);
						int clipH = Math.min(ry + rowH, listBottom) - clipTop;
						this.clickZones.add(new ClickZone(px + 6, clipTop, pw - 18, clipH,
								() -> playSpecificSpotifyTrack(plRef, track)));
					}
				}
			}
			GuiDraw.disableScissor();

			if (this.spotifyTrackMaxScroll > 0.5) {
				int sbX = px + pw - 7;
				GuiDraw.fill(sbX, listTop, sbX + 3, listBottom, 0x33FFFFFF);
				int thumbH = Math.max(18, (int) (viewportH * (viewportH / (double) totalH)));
				int thumbY = listTop + (int) ((viewportH - thumbH) * (this.spotifyTrackScroll / this.spotifyTrackMaxScroll));
				GuiDraw.fill(sbX, thumbY, sbX + 3, thumbY + thumbH, 0xCC1DB954);
			}
		}

		if (!isBlank(this.subtleStatus)) {
			GuiDraw.drawText(this.fontRendererObj, trim(this.subtleStatus, pw - 16), px + 10, py + maxH - 13, this.subtleStatusColor);
		}
	}

	private void renderCleanDiscoverPanel(int mouseX, int mouseY) {
		int pw = Math.min(360, vw() - 32);
		int px = (vw() - pw) / 2;
		int py = getPanelY();
		int maxH = Math.min(200, vh() - py - (isCompactHeight() ? 20 : 28));
		if (maxH < 66) { return; }

		GuiDraw.fill(px, py, px + pw, py + maxH, 0x8A0B0E14);
		GuiDraw.hLine(px, px + pw - 1, py, 0x55FFFFFF);

		int chipX = px + 8;
		int chipY = py + 5;
		for (String[] chip : GENRE_CHIPS) {
			String label = chip[0];
			final String tag = chip[1];
			int cw = this.fontRendererObj.getStringWidth(label) + 10;
			if (chipX + cw > px + pw - 8) { break; }
			boolean active = tag.equals(this.activeGenreChip);
			boolean hov = isHovered(mouseX, mouseY, chipX, chipY, cw, 14);
			GuiDraw.fill(chipX, chipY, chipX + cw, chipY + 14, active ? 0xCCFFFFFF : (hov ? 0x44FFFFFF : 0x22FFFFFF));
			GuiDraw.drawCenteredText(this.fontRendererObj, label, chipX + cw / 2, chipY + 3, active ? 0xFF10131A : 0xDDE6ECF5);
			this.clickZones.add(new ClickZone(chipX, chipY, cw, 14, () -> runDiscoverTag(tag)));
			chipX += cw + 4;
		}

		drawGhostButton(px + pw - 58, getDiscoverSearchY(), 50, 18, this.busyLoading ? "..." : "Search", 0xFFFFFFFF, mouseX, mouseY, this::runDiscoverSearch);

		this.discoverListX = px;
		this.discoverListY = py;
		this.discoverListW = pw;
		this.discoverListH = maxH;
		int listTop = getDiscoverListY();
		int listBottom = py + maxH - 16;
		int viewportH = Math.max(20, listBottom - listTop);
		int rowH = isCompactHeight() ? 19 : 22;
		int rowGap = 2;

		if (this.discoveredStations.isEmpty()) {
			this.discoverMaxScroll = 0.0;
			this.discoverScroll = 0.0;
			String msg = this.busyLoading ? "Finding live stations..." : "Pick a genre above or search 40,000+ live stations";
			GuiDraw.drawCenteredText(this.fontRendererObj, msg, px + pw / 2, listTop + 18, 0x99CBD4E1);
		} else {
			int totalH = this.discoveredStations.size() * (rowH + rowGap) - rowGap;
			this.discoverMaxScroll = Math.max(0.0, totalH - viewportH);
			this.discoverScroll = clampD(this.discoverScroll, 0.0, this.discoverMaxScroll);
			this.discoverTrackTop = listTop;
			this.discoverTrackViewportH = viewportH;
			boolean hasSb = this.discoverMaxScroll > 0.5;
			int rightPad = hasSb ? 12 : 6;

			GuiDraw.enableScissor(px + 1, listTop, px + pw - 1, listBottom, getUiScale());
			int drawY = listTop - (int) Math.round(this.discoverScroll);

			for (int i = 0; i < this.discoveredStations.size(); i++) {
				int rowY = drawY + i * (rowH + rowGap);
				if (rowY + rowH < listTop || rowY > listBottom) {
					continue;
				}
				final int stationIdx = i;
				final RadioBrowserProvider.DiscoveredStation st = this.discoveredStations.get(i);
				boolean selected = this.selectedDiscoverIdx == i;
				boolean inClip = mouseY >= listTop && mouseY <= listBottom;
				boolean hov = inClip && isHovered(mouseX, mouseY, px + 6, rowY, pw - 6 - rightPad, rowH);
				final boolean pinned = this.config.hasCustomStreamUrl(st.streamUrl());

				GuiDraw.fill(px + 6, rowY, px + pw - rightPad, rowY + rowH, selected ? 0x44FFFFFF : (hov ? 0x30FFFFFF : 0x22000000));
				GuiDraw.fill(px + 6, rowY + 3, px + 8, rowY + rowH - 3, selected ? 0xFF4ADE62 : (hov ? 0xFF66E4FF : 0x8866E4FF));

				int pinX = px + pw - rightPad - 18;
				String bitrateText = st.bitrate() > 0 ? st.bitrate() + "k" : "MP3";
				int brW = this.fontRendererObj.getStringWidth(bitrateText);
				int brRightX = pinX - 6;
				int flagX = brRightX - 28 - PixelFlagRenderer.FLAG_W - 6;
				int flagY = rowY + (rowH - PixelFlagRenderer.FLAG_H) / 2;

				int discTextX = px + 14;
				if (this.config.showSpotifyCoverArt && !isBlank(st.safeImageUrl())) {
					if (CoverArtCache.drawCover(st.safeImageUrl(), px + 11, rowY + (rowH - 16) / 2, 16, 0xFFFFFFFF)) {
						discTextX = px + 33;
					}
				}
				GuiDraw.drawText(this.fontRendererObj, trim(st.name(), flagX - discTextX - 4), discTextX, rowY + (rowH - 8) / 2,
						(selected || hov) ? 0xFFFFFFFF : 0xDDE2E7F0);

				PixelFlagRenderer.drawFlag(st.countryCode(), flagX, flagY);
				if (inClip && isHovered(mouseX, mouseY, flagX - 2, flagY - 2, PixelFlagRenderer.FLAG_W + 4, PixelFlagRenderer.FLAG_H + 4)) {
					this.pendingTooltip = PixelFlagRenderer.getFullCountryName(st.countryCode(), st.countryName());
					this.tooltipX = mouseX;
					this.tooltipY = mouseY;
				}

				GuiDraw.drawText(this.fontRendererObj, bitrateText, brRightX - brW, rowY + (rowH - 8) / 2, 0x88AEB6C4);

				boolean pinHov = inClip && isHovered(mouseX, mouseY, pinX, rowY + 2, 16, rowH - 4);
				GuiDraw.drawCenteredText(this.fontRendererObj, pinned ? "v" : "+", pinX + 8, rowY + (rowH - 8) / 2,
						pinned ? 0xFF4ADE62 : (pinHov ? 0xFFFFFFFF : 0xAAAEB6C4));

				int clipTop = Math.max(listTop, rowY);
				int clipH = Math.min(rowY + rowH, listBottom) - clipTop;
				if (clipH > 0) {
					this.clickZones.add(new ClickZone(px + 6, clipTop, (pinX - 2) - (px + 6), clipH, () -> selectAndPlayActiveCarousel(stationIdx)));
					this.clickZones.add(new ClickZone(pinX, clipTop, 16, clipH, () -> {
						playClick();
						if (!pinned) {
							this.config.addCustomStation(st.toRadioStation());
							this.subtleStatus = "Pinned '" + st.name() + "' to RADIO & FAVORITES!";
							this.subtleStatusColor = 0xFF4ADE62;
						}
					}));
				}
			}
			GuiDraw.disableScissor();

			if (hasSb) {
				int sbX = px + pw - 8;
				this.discoverThumbH = Math.max(18, (int) (viewportH * (viewportH / (double) totalH)));
				int thumbY = listTop + (int) ((viewportH - this.discoverThumbH) * (this.discoverScroll / this.discoverMaxScroll));
				boolean sbHov = isHovered(mouseX, mouseY, sbX - 2, listTop, 8, viewportH) || this.draggingScroll == ScrollTarget.DISCOVER;
				GuiDraw.fill(sbX, listTop, sbX + 4, listBottom, 0x33FFFFFF);
				GuiDraw.fill(sbX, thumbY, sbX + 4, thumbY + this.discoverThumbH, sbHov ? 0xFF66E4FF : 0xCC99DCFF);
				this.clickZones.add(new ClickZone(sbX - 2, listTop, 8, viewportH, () -> {
					this.draggingScroll = ScrollTarget.DISCOVER;
					applyScrollFromMouseY(this.clickY, ScrollTarget.DISCOVER);
				}));
			}
		}

		if (!isBlank(this.subtleStatus)) {
			GuiDraw.drawText(this.fontRendererObj, trim(this.subtleStatus, pw - 16), px + 10, py + maxH - 13, this.subtleStatusColor);
		}
	}

	private int getSettingsDrawerY() {
		int ph = getSettingsDrawerH();
		int bottomPad = isCompactHeight() ? 18 : 26;
		return Math.max(8, Math.min(getPanelY() - 16, vh() - ph - bottomPad));
	}

	private int getAddStreamDrawerY() {
		int bottomPad = isCompactHeight() ? 18 : 26;
		return Math.max(8, Math.min(getPanelY() - 10, vh() - 128 - bottomPad));
	}

	private void renderCleanDrawer(int mouseX, int mouseY) {
		int pw = Math.min(340, vw() - 28);
		int ph = this.activeDrawer == SubDrawer.SETTINGS ? getSettingsDrawerH() : 128;
		int px = (vw() - pw) / 2;
		int py = this.activeDrawer == SubDrawer.SETTINGS ? getSettingsDrawerY() : getAddStreamDrawerY();

		GuiDraw.fill(px, py, px + pw, py + ph, 0xDD0D1017);
		GuiDraw.hLine(px, px + pw - 1, py, 0xAAFFFFFF);
		GuiDraw.drawBorder(px, py, pw, ph, 0x44FFFFFF);

		if (this.activeDrawer == SubDrawer.ADD_STREAM) {
			GuiDraw.drawCenteredText(this.fontRendererObj, "ADD CUSTOM LIVE RADIO URL", px + pw / 2, py + 9, 0xFF72F2C8);
			GuiDraw.drawText(this.fontRendererObj, "Station Name", px + 14, py + 25, 0x99CBD4E1);
			GuiDraw.drawText(this.fontRendererObj, "Stream URL (MP3 / Icecast)", px + 14, py + 61, 0x99CBD4E1);

			drawGhostButton(px + pw / 2 - 76, py + ph - 24, 70, 16, "Save", 0xFF4ADE62, mouseX, mouseY, () -> {
				String name = this.primaryInput != null ? this.primaryInput.getText() : "";
				String url = this.secondaryInput != null ? this.secondaryInput.getText() : "";
				if (url.startsWith("http")) {
					this.config.addCustomStation(name, url);
					this.selectedRadioIdx = this.config.getAllStations().size() - 1;
					this.activeMode = RailMode.RADIO;
					this.activeDrawer = SubDrawer.NONE;
					rebuildInputWidgets();
					selectAndPlayActiveCarousel(this.selectedRadioIdx);
				}
			});
			drawGhostButton(px + pw / 2 + 6, py + ph - 24, 70, 16, "Cancel", 0xFFB8C0CF, mouseX, mouseY, () -> {
				playClick();
				this.activeDrawer = SubDrawer.NONE;
				rebuildInputWidgets();
			});
		} else if (this.activeDrawer == SubDrawer.SETTINGS) {
			boolean compact = isCompactHeight();
			GuiDraw.drawCenteredText(this.fontRendererObj, "SETTINGS", px + pw / 2, py + (compact ? 6 : 8), 0xFFFFFFFF);

			int rowStep = compact ? 18 : 22;
			int ry = py + (compact ? 20 : 24);
			drawSettingRow(px + 14, ry, pw - 28, "Now-Playing Toasts",
					this.config.showTrackToasts ? "ON" : "OFF",
					this.config.showTrackToasts ? 0xFF4ADE62 : 0xFF9AA4B8, mouseX, mouseY, () -> {
						this.config.showTrackToasts = !this.config.showTrackToasts;
						this.config.save();
					});
			ry += rowStep;
			drawSettingRow(px + 14, ry, pw - 28, "Cover Art & Station Logos",
					this.config.showSpotifyCoverArt ? "ON" : "OFF",
					this.config.showSpotifyCoverArt ? 0xFF1DB954 : 0xFF9AA4B8, mouseX, mouseY, () -> {
						this.config.showSpotifyCoverArt = !this.config.showSpotifyCoverArt;
						this.config.save();
					});
			ry += rowStep;
			drawSettingRow(px + 14, ry, pw - 28, "Silence Vanilla MC Music",
					this.config.duckVanillaMusic ? "ON" : "OFF",
					this.config.duckVanillaMusic ? 0xFF4ADE62 : 0xFF9AA4B8, mouseX, mouseY, () -> {
						this.config.duckVanillaMusic = !this.config.duckVanillaMusic;
						this.config.save();
					});
			ry += rowStep;
			drawSettingRow(px + 14, ry, pw - 28, "HUD Key Mode [R]",
					this.config.holdToOpen ? "Hold" : "Toggle",
					0xFF66E4FF, mouseX, mouseY, () -> {
						this.config.holdToOpen = !this.config.holdToOpen;
						this.config.save();
					});

			GuiDraw.hLine(px + 14, px + pw - 14, py + (compact ? 97 : 119), 0x33FFFFFF);
			drawGhostButton(px + 14, py + (compact ? 101 : 124), 140, 16, "+ Add Custom Radio URL", 0xFF72F2C8, mouseX, mouseY, () -> {
				playClick();
				this.activeDrawer = SubDrawer.ADD_STREAM;
				rebuildInputWidgets();
			});

			int labelY = py + (compact ? 120 : 146);
			GuiDraw.drawText(this.fontRendererObj, "Spotify Client ID", px + 14, labelY, 0xAA66F2A8);
			int devLinkW = this.fontRendererObj.getStringWidth("Get Client ID ->") + 8;
			int devLinkX = px + pw - 14 - devLinkW;
			if (isHovered(mouseX, mouseY, devLinkX, labelY - 2, devLinkW, 12)) {
				this.pendingTooltip = "Open Spotify Developer Dashboard (Redirect URI: " + SpotifyProvider.redirectUri() + ")";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			drawGhostButton(devLinkX, labelY - 2, devLinkW, 12, "Get Client ID ->", 0xFF66F2A8, mouseX, mouseY, () -> {
				playClick();
				openBrowserUrl("https://developer.spotify.com/dashboard");
				this.subtleStatus = "Opened Spotify Developer Dashboard";
				this.subtleStatusColor = 0xFF66F2A8;
			});

			int inputY = py + getSettingsInputOffsetY();
			int eyeX = px + pw - 14 - 42;
			int eyeY = inputY;
			boolean eyeHov = isHovered(mouseX, mouseY, eyeX, eyeY, 20, 18);
			GuiDraw.fill(eyeX, eyeY, eyeX + 20, eyeY + 18, eyeHov ? 0x44FFFFFF : 0x28FFFFFF);
			GuiDraw.drawBorder(eyeX, eyeY, 20, 18, this.revealSpotifyId ? 0xAA1DB954 : 0x44FFFFFF);
			drawEyeIcon(eyeX + 10, eyeY + 9, this.revealSpotifyId,
					this.revealSpotifyId ? 0xFF66F2A8 : (eyeHov ? 0xFFFFFFFF : 0xFFCBD4E1));
			if (eyeHov) {
				this.pendingTooltip = this.revealSpotifyId ? "Hide Spotify Client ID" : "Show Spotify Client ID";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			this.clickZones.add(new ClickZone(eyeX, eyeY, 20, 18, () -> {
				playClick();
				this.revealSpotifyId = !this.revealSpotifyId;
			}));

			int rmX = px + pw - 14 - 20;
			int rmY = inputY;
			boolean rmHov = isHovered(mouseX, mouseY, rmX, rmY, 20, 18);
			GuiDraw.fill(rmX, rmY, rmX + 20, rmY + 18, rmHov ? 0x55F26464 : 0x28FFFFFF);
			GuiDraw.drawBorder(rmX, rmY, 20, 18, rmHov ? 0xCCF26464 : 0x44FFFFFF);
			GuiDraw.drawCenteredText(this.fontRendererObj, "x", rmX + 10, rmY + 5, rmHov ? 0xFFFF7A7A : 0xFFF26464);
			if (rmHov) {
				this.pendingTooltip = "Remove Spotify Client ID & Disconnect";
				this.tooltipX = mouseX;
				this.tooltipY = mouseY;
			}
			this.clickZones.add(new ClickZone(rmX, rmY, 20, 18, () -> {
				playClick();
				disconnectSpotifyToFreeMode();
			}));

			int btnBottomY = py + ph - (compact ? 20 : 24);
			drawGhostButton(px + pw - 118, btnBottomY, 104, 16, "Connect Spotify", 0xFF1DB954, mouseX, mouseY, () -> {
				playClick();
				if (this.primaryInput != null) {
					this.config.spotifyClientId = this.primaryInput.getText().trim();
					this.config.save();
				}
				String url = this.spotify.startPkceLogin(this.config, () -> {
					this.spotify.fetchPlaylistsAsync(this.config).thenAccept(list -> {
						if (this.mc != null) {
							this.mc.addScheduledTask(() -> this.spotifyPlaylists = list);
						}
					});
				});
				if (url != null) {
					openBrowserUrl(url);
				}
				this.subtleStatus = this.spotify.getStatusMessage();
			});

			drawGhostButton(px + 14, btnBottomY, 62, 16, "Done", 0xFFFFFFFF, mouseX, mouseY, () -> {
				playClick();
				boolean clearedId = false;
				if (this.primaryInput != null) {
					String nextId = this.primaryInput.getText().trim();
					if (isBlank(nextId) && (!isBlank(this.config.spotifyClientId) || !isBlank(this.config.spotifyRefreshToken))) {
						clearedId = true;
					} else {
						this.config.spotifyClientId = nextId;
						this.config.save();
					}
				}
				this.activeDrawer = SubDrawer.NONE;
				rebuildInputWidgets();
				if (clearedId) {
					disconnectSpotifyToFreeMode();
				}
			});
		}
	}

	private void drawSettingRow(int x, int y, int w, String label, String value, int valColor, int mouseX, int mouseY, Runnable onToggle) {
		GuiDraw.drawText(this.fontRendererObj, label, x, y + 4, 0xDDE6ECF5);
		drawGhostButton(x + w - 72, y, 72, 16, value, valColor, mouseX, mouseY, () -> {
			playClick();
			onToggle.run();
		});
	}

	private void renderBottomRightStatusCard() {
		int cw = 172;
		int ch = 48;
		int cx = vw() - cw - 16;
		int cy = vh() - ch - 28;

		GuiDraw.fill(cx + cw - 26, cy - 7, cx + cw - 23, cy - 4, 0xFFFFFFFF);
		GuiDraw.fill(cx + cw - 19, cy - 7, cx + cw - 16, cy - 4, 0x55FFFFFF);
		GuiDraw.fill(cx + cw - 12, cy - 7, cx + cw - 9, cy - 4, 0x55FFFFFF);

		GuiDraw.fill(cx, cy, cx + cw, cy + ch, 0x8A0D1016);
		GuiDraw.hLine(cx, cx + cw - 1, cy, 0x33FFFFFF);

		String biomeName = getCurrentBiomeLabel();
		String vehicleName = getCurrentTransportLabel();
		boolean spotifyActiveFallback = this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.OFF
				&& this.activeMode == RailMode.SPOTIFY
				&& this.spotify.isSpotifyPlaying();
		String sourceLabel = spotifyActiveFallback
				? "SPOTIFY"
				: (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.OFF ? "OFF" : this.audio.getCurrentSourceTag());
		int sourceCol = (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.PLAYING || spotifyActiveFallback)
				? 0xFF55E06E
				: (this.audio.getStatus() == RadioAudioEngine.PlaybackStatus.ERROR ? 0xFFF26464 : 0xFF9AA4B8);

		GuiDraw.drawText(this.fontRendererObj, trim(biomeName, cw - 16), cx + 8, cy + 6, 0x99CBD4E1);
		GuiDraw.drawText(this.fontRendererObj, trim(vehicleName, cw - 14), cx + 8, cy + 17, 0xFFFFFFFF);
		GuiDraw.hLine(cx + 8, cx + cw - 8, cy + 30, 0x30FFFFFF);
		GuiDraw.drawText(this.fontRendererObj, "SOURCE", cx + 8, cy + 35, 0x99CBD4E1);
		int sw = this.fontRendererObj.getStringWidth(sourceLabel);
		GuiDraw.drawText(this.fontRendererObj, sourceLabel, cx + cw - sw - 8, cy + 35, sourceCol);
	}

	private void renderHoverTooltip(String text, int mx, int my) {
		int padX = 6;
		int tw = this.fontRendererObj.getStringWidth(text) + padX * 2;
		int th = 16;
		int tx = Math.min(mx + 10, vw() - tw - 6);
		int ty = Math.max(6, my - 20);
		GuiDraw.fill(tx, ty, tx + tw, ty + th, 0xF010131A);
		GuiDraw.drawBorder(tx, ty, tw, th, 0xCCFFFFFF);
		GuiDraw.drawText(this.fontRendererObj, text, tx + padX, ty + 4, 0xFFFFFFFF);
	}

	private void drawGhostButton(int x, int y, int w, int h, String label, int textCol, int mouseX, int mouseY, Runnable action) {
		boolean hov = isHovered(mouseX, mouseY, x, y, w, h);
		if (hov) {
			GuiDraw.fill(x, y, x + w, y + h, 0x3AFFFFFF);
		}
		GuiDraw.drawCenteredText(this.fontRendererObj, label, x + w / 2, y + (h - 8) / 2, hov ? 0xFFFFFFFF : textCol);
		this.clickZones.add(new ClickZone(x, y, w, h, action));
	}

	private void adjustRadioVolume(float delta) {
		playClick();
		this.config.volume = clampF(Math.round((this.config.volume + delta) * 100.0F) / 100.0F, 0.0F, 1.0F);
		this.config.save();
		this.audio.setVolume(this.config.volume);
	}

	private void adjustSpotifyVolume(int deltaPercent) {
		playClick();
		int nextPct = Math.max(0, Math.min(100, this.spotify.getDeviceVolumePercent() + deltaPercent));
		this.spotify.setVolumePercentAsync(this.config, nextPct);
	}

	private void applyVolumeFromMouseX(int mx, boolean isSpotify, boolean sendImmediately) {
		if (this.activeVolTrackW <= 0) { return; }
		double ratio = clampD((mx - this.activeVolTrackX) / (double) this.activeVolTrackW, 0.0, 1.0);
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
			if (sendImmediately) { this.config.save(); }
		}
	}

	private void delayedSpotifyPoll() {
		CompletableFuture.runAsync(() -> {
			try { Thread.sleep(380); } catch (InterruptedException ignored) {}
			pollSpotifyNowPlaying();
		});
	}

	private void delayedSpotifyTrackChangePoll(final String prevTitle) {
		java.util.concurrent.CompletableFuture.runAsync(() -> {
			SpotifyProvider.NowPlaying latest = null;
			for (int attempt = 0; attempt < 4; attempt++) {
				try {
					Thread.sleep(attempt == 0 ? 320 : 350);
				} catch (InterruptedException ignored) {
					break;
				}
				this.lastSpotifyPollMs = System.currentTimeMillis();
				latest = this.spotify.fetchCurrentlyPlayingAsync(this.config).join();
				if (latest != null && latest.playing() && (prevTitle == null || prevTitle.trim().isEmpty() || !latest.title().equalsIgnoreCase(prevTitle))) {
					break;
				}
			}
			if (latest != null && !this.audio.isLiveRadioStreaming()) {
				MineRadio6Client.syncSpotifyFromNowPlaying(latest);
			}
		});
	}

	private void runDiscoverTag(String tag) {
		playClick();
		this.activeGenreChip = tag;
		this.busyLoading = true;
		this.subtleStatus = "Loading " + tag + " stations...";
		this.subtleStatusColor = 0xFFF0B84C;
		this.radioBrowser.searchByTagAsync(tag).thenAccept(this::handleDiscoverResult);
	}

	private void runDiscoverSearch() {
		if (this.primaryInput == null || isBlank(this.primaryInput.getText())) { return; }
		playClick();
		this.activeGenreChip = "";
		this.busyLoading = true;
		this.subtleStatus = "Searching live stations...";
		this.subtleStatusColor = 0xFFF0B84C;
		this.radioBrowser.searchByQueryAsync(this.primaryInput.getText().trim()).thenAccept(this::handleDiscoverResult);
	}

	private void handleDiscoverResult(final RadioBrowserProvider.SearchResult res) {
		if (this.mc != null) {
			this.mc.addScheduledTask(() -> {
				this.busyLoading = false;
				this.discoveredStations = res.stations();
				this.selectedDiscoverIdx = 0;
				saveSessionState();
				if (res.stations().isEmpty()) {
					this.subtleStatus = res.hasError() ? res.errorMessage() : "No stations found.";
					this.subtleStatusColor = 0xFFF26464;
				} else {
					this.subtleStatus = res.stations().size() + " live stations - scroll wheel or click to play";
					this.subtleStatusColor = 0xFF55E06E;
				}
			});
		}
	}

	private void playSpotifyPlaylist(final SpotifyProvider.SpotifyPlaylist pl) {
		playClick();
		this.audio.stop();
		this.subtleStatus = "Starting " + pl.name() + " on Spotify...";
		this.subtleStatusColor = 0xFF1DB954;
		this.spotify.playContextAsync(this.config, pl.uri()).thenAccept(ok -> {
			if (ok) {
				try { Thread.sleep(400); } catch (InterruptedException ignored) {}
				this.spotify.fetchCurrentlyPlayingAsync(this.config).thenAccept(np -> {
					if (!this.audio.isLiveRadioStreaming()) {
						String title = np != null ? np.title() : pl.name();
						String artist = np != null ? np.artist() : "SPOTIFY REMOTE";
						String art = np != null && !isBlank(np.imageUrl()) ? np.imageUrl() : pl.imageUrl();
						this.audio.setExternalNowPlaying(pl.name().toUpperCase(), title, artist, "SPOTIFY", 0xFF1DB954, art);
					}
				});
			}
			if (this.mc != null) {
				this.mc.addScheduledTask(() -> {
					this.subtleStatus = this.spotify.getStatusMessage();
					this.subtleStatusColor = ok ? 0xFF4ADE62 : 0xFFF26464;
				});
			}
		});
	}

	private void playSpecificSpotifyTrack(final SpotifyProvider.SpotifyPlaylist pl, final SpotifyProvider.SpotifyTrack track) {
		playClick();
		this.audio.stop();
		this.subtleStatus = "Playing " + track.title() + "...";
		this.subtleStatusColor = 0xFF1DB954;
		this.spotify.playTrackInContextAsync(this.config, pl.uri(), track.uri()).thenAccept(ok -> {
			if (ok && !this.audio.isLiveRadioStreaming()) {
				this.audio.setExternalNowPlaying(pl.name().toUpperCase(), track.title(), track.artist(), "SPOTIFY", 0xFF1DB954, track.imageUrl());
			}
			if (this.mc != null) {
				this.mc.addScheduledTask(() -> {
					this.subtleStatus = this.spotify.getStatusMessage();
					this.subtleStatusColor = ok ? 0xFF4ADE62 : 0xFFF26464;
				});
			}
		});
	}

	private String getCurrentTransportLabel() {
		if (this.mc == null || this.mc.thePlayer == null) { return "MINECRAFT"; }
		Entity vehicle = this.mc.thePlayer.ridingEntity;
		if (vehicle != null) {
			return vehicle.getDisplayName().getUnformattedText().toUpperCase();
		}
		if (this.mc.thePlayer.isInWater()) { return "SWIMMING"; }
		return "ON FOOT";
	}

	private String getCurrentBiomeLabel() {
		if (this.mc == null || this.mc.thePlayer == null || this.mc.theWorld == null) { return "OVERWORLD"; }
		try {
			return this.mc.theWorld.getBiomeGenForCoords(this.mc.thePlayer.getPosition()).biomeName.toUpperCase();
		} catch (Exception e) {
			return "OVERWORLD";
		}
	}

	private String trim(String text, int maxW) {
		if (text == null || maxW <= 0) { return ""; }
		if (this.fontRendererObj.getStringWidth(text) <= maxW) { return text; }
		return this.fontRendererObj.trimStringToWidth(text, Math.max(0, maxW - this.fontRendererObj.getStringWidth("..."))) + "...";
	}

	private static void drawEyeIcon(int cx, int cy, boolean open, int color) {
		GuiDraw.fill(cx - 3, cy - 3, cx + 3, cy - 2, color);
		GuiDraw.fill(cx - 5, cy - 2, cx - 3, cy - 1, color);
		GuiDraw.fill(cx + 3, cy - 2, cx + 5, cy - 1, color);
		GuiDraw.fill(cx - 6, cy - 1, cx - 5, cy + 1, color);
		GuiDraw.fill(cx + 5, cy - 1, cx + 6, cy + 1, color);
		GuiDraw.fill(cx - 5, cy + 1, cx - 3, cy + 2, color);
		GuiDraw.fill(cx + 3, cy + 1, cx + 5, cy + 2, color);
		GuiDraw.fill(cx - 3, cy + 2, cx + 3, cy + 3, color);
		GuiDraw.fill(cx - 1, cy - 1, cx + 1, cy + 1, color);
		if (!open) {
			for (int d = -4; d <= 4; d++) {
				GuiDraw.fill(cx + d, cy - d, cx + d + 1, cy - d + 1, color);
			}
		}
	}

	private static boolean isHovered(int mx, int my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	private static boolean isBlank(String s) {
		return s == null || s.trim().isEmpty();
	}

	private static float clampF(float v, float min, float max) {
		return Math.max(min, Math.min(max, v));
	}

	private static double clampD(double v, double min, double max) {
		return Math.max(min, Math.min(max, v));
	}

	private static void openBrowserUrl(String url) {
		try {
			String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
			if (os.contains("win")) {
				new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
			} else if (os.contains("mac")) {
				new ProcessBuilder("open", url).start();
			} else {
				new ProcessBuilder("xdg-open", url).start();
			}
		} catch (Exception e) {
			MineRadio6Client.LOGGER.warn("Failed to open browser URL: {}", e.getMessage());
		}
	}

	private void playClick() {
		if (this.mc != null) {
			this.mc.getSoundHandler().playSound(PositionedSoundRecord.create(new ResourceLocation("gui.button.press"), 1.0F));
		}
	}

	private void applyScrollFromMouseY(int my, ScrollTarget target) {
		int trackTop = 0;
		int viewportH = 1;
		int thumbH = 18;
		double maxScroll = 0.0;
		if (target == ScrollTarget.DISCOVER) {
			trackTop = this.discoverTrackTop;
			viewportH = this.discoverTrackViewportH;
			thumbH = this.discoverThumbH;
			maxScroll = this.discoverMaxScroll;
		} else if (target == ScrollTarget.FAVORITES) {
			trackTop = this.favoritesTrackTop;
			viewportH = this.favoritesTrackViewportH;
			thumbH = this.favoritesThumbH;
			maxScroll = this.favoritesMaxScroll;
		} else if (target == ScrollTarget.SPOTIFY) {
			trackTop = this.spotifyTrackTop;
			viewportH = this.spotifyTrackViewportH;
			thumbH = this.spotifyThumbH;
			maxScroll = this.spotifyTrackMaxScroll;
		} else {
			return;
		}
		int travel = Math.max(1, viewportH - thumbH);
		double ratio = clampD((my - trackTop - thumbH / 2.0) / travel, 0.0, 1.0);
		double next = ratio * maxScroll;
		if (target == ScrollTarget.DISCOVER) {
			this.discoverScroll = next;
		} else if (target == ScrollTarget.FAVORITES) {
			this.favoritesScroll = next;
		} else if (target == ScrollTarget.SPOTIFY) {
			this.spotifyTrackScroll = next;
		}
	}

	@Override
	protected void mouseClicked(int mx, int my, int mouseButton) throws IOException {
		float scale = getUiScale();
		mx = Math.round(mx / scale);
		my = Math.round(my / scale);
		this.clickY = my;
		if (mouseButton == 0) {
			if (this.primaryInput != null && this.primaryInput.isMouseOver(mx, my)) {
				activateTextInput(this.primaryInput);
				this.primaryInput.mouseClicked(mx, my, mouseButton);
				return;
			}
			if (this.secondaryInput != null && this.secondaryInput.isMouseOver(mx, my)) {
				activateTextInput(this.secondaryInput);
				this.secondaryInput.mouseClicked(mx, my, mouseButton);
				return;
			}
			deactivateTextInputs();
			for (ClickZone zone : this.clickZones) {
				if (zone.contains(mx, my)) {
					zone.action.run();
					return;
				}
			}
		}
		super.mouseClicked(mx, my, mouseButton);
	}

	@Override
	protected void mouseClickMove(int mx, int my, int clickedMouseButton, long timeSinceLastClick) {
		if (this.draggingVolume && clickedMouseButton == 0) {
			applyVolumeFromMouseX(Math.round(mx / getUiScale()), this.activeVolIsSpotify, false);
			return;
		}
		if (this.draggingScroll != ScrollTarget.NONE && clickedMouseButton == 0) {
			applyScrollFromMouseY(Math.round(my / getUiScale()), this.draggingScroll);
			return;
		}
		super.mouseClickMove(mx, my, clickedMouseButton, timeSinceLastClick);
	}

	@Override
	protected void mouseReleased(int mx, int my, int state) {
		if (this.draggingVolume) {
			this.draggingVolume = false;
			applyVolumeFromMouseX(Math.round(mx / getUiScale()), this.activeVolIsSpotify, true);
			return;
		}
		if (this.draggingScroll != ScrollTarget.NONE) {
			this.draggingScroll = ScrollTarget.NONE;
			return;
		}
		super.mouseReleased(mx, my, state);
	}

	@Override
	public void handleMouseInput() throws IOException {
		super.handleMouseInput();
		int dWheel = Mouse.getEventDWheel();
		if (dWheel != 0 && this.activeDrawer == SubDrawer.NONE) {
			float sc = getUiScale();
			int mx = Math.round((Mouse.getEventX() * this.width / (float) this.mc.displayWidth) / sc);
			int my = Math.round((this.height - Mouse.getEventY() * this.height / (float) this.mc.displayHeight - 1) / sc);
			if (this.activeMode == RailMode.DISCOVER
					&& this.discoverListW > 0
					&& isHovered(mx, my, this.discoverListX, this.discoverListY, this.discoverListW, this.discoverListH)) {
				if (this.discoverMaxScroll > 0.5) {
					this.discoverScroll = clampD(this.discoverScroll - (dWheel > 0 ? 24.0 : -24.0), 0.0, this.discoverMaxScroll);
				}
				return;
			}
			if (this.activeMode == RailMode.SPOTIFY
					&& this.spotifyListW > 0
					&& isHovered(mx, my, this.spotifyListX, this.spotifyListY, this.spotifyListW, this.spotifyListH)) {
				if (this.spotifyTrackMaxScroll > 0.5) {
					this.spotifyTrackScroll = clampD(this.spotifyTrackScroll - (dWheel > 0 ? 24.0 : -24.0), 0.0, this.spotifyTrackMaxScroll);
				}
				return;
			}
			stepActiveCarousel(dWheel > 0 ? -1 : 1);
		}
	}

	@Override
	protected void keyTyped(char typedChar, int keyCode) throws IOException {
		if (isTypingInTextBox()) {
			if ((keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER)
					&& this.activeMode == RailMode.DISCOVER && this.activeDrawer == SubDrawer.NONE) {
				runDiscoverSearch();
				deactivateTextInputs();
				return;
			}
			if (keyCode == Keyboard.KEY_ESCAPE) {
				deactivateTextInputs();
				return;
			}
			if (this.primaryInput != null && this.primaryInput.isFocused()) {
				this.primaryInput.textboxKeyTyped(typedChar, keyCode);
				return;
			}
			if (this.secondaryInput != null && this.secondaryInput.isFocused()) {
				this.secondaryInput.textboxKeyTyped(typedChar, keyCode);
				return;
			}
			return;
		}

		if (keyCode == Keyboard.KEY_Q || keyCode == Keyboard.KEY_LEFT) {
			stepActiveCarousel(-1);
			return;
		}
		if (keyCode == Keyboard.KEY_E || keyCode == Keyboard.KEY_RIGHT) {
			stepActiveCarousel(1);
			return;
		}
		if (keyCode == Keyboard.KEY_UP) {
			RailMode[] vals = RailMode.values();
			this.activeMode = vals[Math.floorMod(this.activeMode.ordinal() - 1, vals.length)];
			this.activeDrawer = SubDrawer.NONE;
			this.subtleStatus = "";
			rebuildInputWidgets();
			saveSessionState();
			if (this.activeMode == RailMode.DISCOVER && this.discoveredStations.isEmpty() && !this.busyLoading) {
				runDiscoverTag("lofi");
			}
			playClick();
			return;
		}
		if (keyCode == Keyboard.KEY_DOWN) {
			RailMode[] vals = RailMode.values();
			this.activeMode = vals[Math.floorMod(this.activeMode.ordinal() + 1, vals.length)];
			this.activeDrawer = SubDrawer.NONE;
			this.subtleStatus = "";
			rebuildInputWidgets();
			saveSessionState();
			if (this.activeMode == RailMode.DISCOVER && this.discoveredStations.isEmpty() && !this.busyLoading) {
				runDiscoverTag("lofi");
			}
			playClick();
			return;
		}
		if (keyCode == Keyboard.KEY_X) {
			playClick();
			List<CarouselItem> items = getActiveCarouselItems();
			togglePower(items, getActiveCarouselIndex(items.size()));
			return;
		}
		if (keyCode == Keyboard.KEY_ESCAPE) {
			this.mc.displayGuiScreen(null);
			return;
		}
		if (MineRadio6Client.matchesOpenRadioKey(keyCode)) {
			if (this.config.holdToOpen) { return; }
			if (this.openKeyReleasedSinceOpen && System.currentTimeMillis() - this.openedAtMs >= 140L) {
				this.mc.displayGuiScreen(null);
			}
		}
	}
}
