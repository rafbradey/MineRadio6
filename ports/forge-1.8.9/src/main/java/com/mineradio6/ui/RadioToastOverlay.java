package com.mineradio6.ui;

import com.mineradio6.MineRadio6Client;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;

/**
 * Top-center Now Playing toast overlay for MC 1.8.9.
 */
public final class RadioToastOverlay {
	private static final long DISPLAY_DURATION_MS = 4500L;
	private static final long FADE_MS = 500L;

	private volatile String station = "";
	private volatile String title = "";
	private volatile String artist = "";
	private volatile String artworkUrl = "";
	private volatile int accentColor = 0xFFFFE66D;
	private volatile long shownAtMs = 0L;

	public void show(String station, String title, String artist, int accentColor) {
		show(station, title, artist, accentColor, "");
	}

	public void show(String station, String title, String artist, int accentColor, String artworkUrl) {
		if (!MineRadio6Client.getConfig().showTrackToasts) {
			return;
		}
		this.station = station != null ? station : "";
		this.title = title != null ? title : "";
		this.artist = artist != null ? artist : "";
		this.accentColor = accentColor;
		this.artworkUrl = artworkUrl != null ? artworkUrl : "";
		if (!this.artworkUrl.trim().isEmpty() && MineRadio6Client.getConfig().showSpotifyCoverArt) {
			CoverArtCache.getOrRequest(this.artworkUrl);
		}
		this.shownAtMs = System.currentTimeMillis();
	}

	public void render() {
		Minecraft mc = Minecraft.getMinecraft();
		if (mc == null || mc.currentScreen instanceof MineRadioScreen) {
			return;
		}
		long elapsed = System.currentTimeMillis() - this.shownAtMs;
		if (this.shownAtMs == 0L || elapsed > DISPLAY_DURATION_MS || this.station.trim().isEmpty()) {
			return;
		}

		float alpha = 1.0F;
		if (elapsed < 220L) {
			alpha = elapsed / 220.0F;
		} else if (elapsed > DISPLAY_DURATION_MS - FADE_MS) {
			alpha = Math.max(0.0F, (DISPLAY_DURATION_MS - elapsed) / (float) FADE_MS);
		}
		if (alpha <= 0.03F) {
			return;
		}

		ScaledResolution sr = new ScaledResolution(mc);
		int guiW = sr.getScaledWidth();
		FontRenderer font = mc.fontRendererObj;

		String line1 = this.station.toUpperCase();
		String line2 = this.title.trim().isEmpty() ? "LIVE STREAM" : this.title;
		String line3 = this.artist;

		int maxW = Math.min(280, guiW - 40);
		boolean showArt = MineRadio6Client.getConfig().showSpotifyCoverArt
				&& !this.artworkUrl.trim().isEmpty()
				&& CoverArtCache.getOrRequest(this.artworkUrl) != null;
		int artSize = showArt ? 34 : 0;
		int artPad = showArt ? artSize + 10 : 0;

		int contentW = Math.max(font.getStringWidth(line1), Math.max(font.getStringWidth(line2), font.getStringWidth(line3)));
		int boxW = Math.max(160 + artPad, Math.min(maxW, contentW + 28 + artPad));
		int boxH = Math.max(line3.trim().isEmpty() ? 34 : 46, showArt ? 46 : 34);
		int bx = (guiW - boxW) / 2;
		int by = 10;

		int bgAlpha = (int) (alpha * 195);
		int textAlpha = (int) (alpha * 255);
		int mutedAlpha = (int) (alpha * 190);

		int bg = (bgAlpha << 24) | 0x10131A;
		int border = (bgAlpha << 24) | 0x3D4350;
		int accent = (textAlpha << 24) | (this.accentColor & 0x00FFFFFF);
		int white = (textAlpha << 24) | 0xF5F7FB;
		int muted = (mutedAlpha << 24) | 0xB8C0CF;

		GuiDraw.fill(bx, by, bx + boxW, by + boxH, bg);
		GuiDraw.drawBorder(bx, by, boxW, boxH, border);
		GuiDraw.fill(bx, by, bx + boxW, by + 2, accent);

		if (showArt) {
			int ax = bx + 7;
			int ay = by + (boxH - artSize) / 2 + 1;
			CoverArtCache.drawCover(this.artworkUrl, ax, ay, artSize, white);
			int textX = ax + artSize + 8;
			int textMaxW = boxW - (textX - bx) - 8;
			GuiDraw.drawText(font, trim(font, line1, textMaxW), textX, by + 7, accent);
			GuiDraw.drawText(font, trim(font, line2, textMaxW), textX, by + 19, white);
			if (!line3.trim().isEmpty()) {
				GuiDraw.drawText(font, trim(font, line3, textMaxW), textX, by + 31, muted);
			}
		} else {
			GuiDraw.drawCenteredText(font, trim(font, line1, boxW - 14), bx + boxW / 2, by + 6, accent);
			GuiDraw.drawCenteredText(font, trim(font, line2, boxW - 14), bx + boxW / 2, by + 18, white);
			if (!line3.trim().isEmpty()) {
				GuiDraw.drawCenteredText(font, trim(font, line3, boxW - 14), bx + boxW / 2, by + 30, muted);
			}
		}
	}

	private static String trim(FontRenderer font, String text, int maxW) {
		if (font.getStringWidth(text) <= maxW) {
			return text;
		}
		return font.trimStringToWidth(text, Math.max(0, maxW - font.getStringWidth("..."))) + "...";
	}
}
