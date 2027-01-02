package com.mineradio6.ui;

import com.mineradio6.MineRadio6Client;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.resources.Identifier;

/** A single now-playing toast. Rapid skips replace the pending track with the latest one. */
public final class RadioToastOverlay implements HudElement {
	private static final long DISPLAY_DURATION_MS = 4500L;
	private static final long FADE_MS = 500L;
	private static final int ART_SIZE = 34;
	private final AtomicReference<Toast> current = new AtomicReference<>();

	// The audio thread publishes all metadata together. Only the client touches the timer and layout.
	static final class Toast {
		String station;
		final String title;
		final String artist;
		final int accent;
		final boolean spotify;
		String artwork;
		private long firstVisibleNanos;
		private Layout layout;

		Toast(String station, String title, String artist, int accent, String artwork, boolean spotify) {
			this.station = station;
			this.title = title;
			this.artist = artist;
			this.accent = accent;
			this.artwork = artwork;
			this.spotify = spotify;
		}

		void updateArtwork(String station, String title, String artist, String url) {
			if (!this.spotify || !this.title.equals(title) || !this.artist.equals(artist)) {
				return;
			}
			if (station != null && !station.isBlank() && !this.station.equals(station)) {
				this.station = station;
				this.layout = null;
			}
			if (url != null && !url.isBlank()) {
				this.artwork = url;
			}
		}

		long elapsedMs(long nowNanos, boolean hidden) {
			if (this.firstVisibleNanos == 0L) {
				if (hidden) {
					return -1L;
				}
				this.firstVisibleNanos = nowNanos;
			}
			return (nowNanos - this.firstVisibleNanos) / 1_000_000L;
		}
	}

	public void show(String station, String title, String artist, int accentColor) {
		show(station, title, artist, accentColor, "");
	}

	public void clear() {
		this.current.set(null);
	}

	public void show(String station, String title, String artist, int accentColor, String artworkUrl) {
		publish(station, title, artist, accentColor, artworkUrl, false);
	}

	public void showSpotify(String station, String title, String artist, int accentColor, String artworkUrl) {
		publish(station, title, artist, accentColor, artworkUrl, true);
	}

	private void publish(String station, String title, String artist, int accentColor, String artworkUrl, boolean spotify) {
		if (MineRadio6Client.getConfig().showTrackToasts && station != null && !station.isBlank()) {
			this.current.set(new Toast(station, title != null ? title : "", artist != null ? artist : "",
					accentColor, artworkUrl != null ? artworkUrl : "", spotify));
		}
	}

	/** The client may receive a thumbnail and album or playlist header on a later poll. */
	public void updateArtwork(String station, String title, String artist, String artworkUrl) {
		Toast toast = this.current.get();
		if (toast != null) {
			toast.updateArtwork(station, title, artist, artworkUrl);
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g) {
		Toast toast = this.current.get();
		if (toast == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		boolean hidden = mc.gui.screen() instanceof MineRadioScreen;
		long elapsed = toast.elapsedMs(System.nanoTime(), hidden);
		if (!MineRadio6Client.getConfig().showTrackToasts || elapsed >= DISPLAY_DURATION_MS) {
			this.current.compareAndSet(toast, null);
			return;
		}

		// Prefetch behind the wheel, but start the display clock only on the first visible frame.
		int maxW = Math.min(280, g.guiWidth() - 40);
		Identifier art = MineRadio6Client.getConfig().showSpotifyCoverArt && maxW >= 120
				? CoverArtCache.getOrRequest(toast.artwork) : null;
		if (hidden || maxW < 32) {
			return;
		}
		float alpha = Math.min(1.0F, Math.min(elapsed / 220.0F, (DISPLAY_DURATION_MS - elapsed) / (float) FADE_MS));
		if (alpha <= 0.03F) {
			return;
		}

		Font font = mc.font;
		Layout layout = toast.layout;
		if (layout == null || layout.font != font || layout.maxWidth != maxW || layout.showArt != (art != null)) {
			toast.layout = layout = new Layout(toast, font, maxW, art != null);
		}
		int bx = (g.guiWidth() - layout.width) / 2;
		int by = 10;
		int right = bx + layout.width;
		int bottom = by + layout.height;
		int bgAlpha = (int) (alpha * 195);
		int textAlpha = (int) (alpha * 255);
		int bg = (bgAlpha << 24) | 0x10131A;
		int border = (bgAlpha << 24) | 0x3D4350;
		int accent = (textAlpha << 24) | (toast.accent & 0x00FFFFFF);
		int white = (textAlpha << 24) | 0xF5F7FB;
		int muted = ((int) (alpha * 190) << 24) | 0xB8C0CF;

		g.fill(bx, by, right, bottom, bg);
		g.horizontalLine(bx, right - 1, bottom - 1, border);
		g.verticalLine(bx, by, bottom - 1, border);
		g.verticalLine(right - 1, by, bottom - 1, border);
		g.fill(bx, by, right, by + 2, accent);
		if (art != null) {
			g.blit(GuiPipeline.TEXTURED, art, bx + 7, by + 7, 0F, 0F, ART_SIZE, ART_SIZE, ART_SIZE, ART_SIZE,
					(textAlpha << 24) | 0xFFFFFF);
		}
		int y = by + (layout.height - (layout.artist == null ? 20 : 32)) / 2;
		g.text(font, layout.station.text, bx + layout.station.x, y, accent);
		g.text(font, layout.title.text, bx + layout.title.x, y + 12, white);
		if (layout.artist != null) {
			g.text(font, layout.artist.text, bx + layout.artist.x, y + 24, muted);
		}
	}

	private record Line(String text, int x) {}

	/** Recalculate only when a new toast, a resize, a new font or decoded art changes the layout. */
	private static final class Layout {
		final Font font;
		final int maxWidth;
		final boolean showArt;
		final int width;
		final int height;
		final Line station;
		final Line title;
		final Line artist;

		Layout(Toast toast, Font font, int maxWidth, boolean showArt) {
			this.font = font;
			this.maxWidth = maxWidth;
			this.showArt = showArt;
			String station = toast.station.toUpperCase(Locale.ROOT);
			String title = toast.title.isBlank() ? "LIVE STREAM" : toast.title;
			int pad = showArt ? ART_SIZE + 10 : 0;
			int content = Math.max(font.width(station), Math.max(font.width(title), font.width(toast.artist)));
			this.width = Math.min(maxWidth, Math.max(160, content + 28) + pad);
			this.height = showArt || !toast.artist.isBlank() ? 46 : 34;
			this.station = line(station);
			this.title = line(title);
			this.artist = toast.artist.isBlank() ? null : line(toast.artist);
		}

		private Line line(String text) {
			int left = this.showArt ? ART_SIZE + 15 : 7;
			int available = this.width - left - 8;
			if (this.font.width(text) > available) {
				text = this.font.plainSubstrByWidth(text, Math.max(0, available - this.font.width("..."))) + "...";
			}
			return new Line(text, this.showArt ? left : (this.width - this.font.width(text)) / 2);
		}
	}
}
