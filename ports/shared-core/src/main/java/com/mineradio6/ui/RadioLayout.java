package com.mineradio6.ui;

/** Virtual coordinates shared by rendering, widget placement, mouse hit testing and layout tests. */
public record RadioLayout(float scale, int width, int height) {
	public static RadioLayout fit(int width, int height, double guiScale) {
		double raw = Math.min(width / 740.0, height / 410.0);
		double scale = Math.max(0.50, Math.min(1.0, raw));
		if (raw < 1 && guiScale >= 3) {
			double physical = Math.max(1, Math.floor(guiScale * raw));
			if (physical < 2 && width * guiScale >= 1280 && height * guiScale >= 700) {
				physical = 2;
			}
			if (physical / guiScale >= 0.45) {
				scale = physical / guiScale;
			}
		}
		// Preserve the controls and footer even in short, wide windows.
		float fitted = (float) Math.min(scale, Math.min(Math.max(1, width) / 440.0, Math.max(1, height) / 240.0));
		return new RadioLayout(fitted, Math.round(width / fitted), Math.round(height / fitted));
	}

	public boolean compact() {
		return height < 320;
	}

	public int tileSize() {
		return width < 460 ? 52 : width < 560 ? 58 : 68;
	}

	public int top() {
		return compact() ? 8 : 18;
	}

	public int nowPlayingY() {
		return top() + tileSize() + (compact() ? 4 : 8);
	}

	public int volumeY() {
		return nowPlayingY() + (compact() ? 48 : 58);
	}

	public int controlsY() {
		return volumeY() + (compact() ? 19 : 23);
	}

	public int hintY() {
		return height - (compact() ? 13 : 18);
	}

	public boolean showCard(boolean panel, boolean freeSpotify) {
		int cardLeft = width - 188;
		int cardTop = height - 83;
		if (panel) {
			return width / 2 + 184 + 8 < cardLeft;
		}
		int contentBottom = freeSpotify ? controlsY() + 34 : volumeY() + 14;
		return cardTop >= contentBottom + 6 || width / 2 + 180 + 8 < cardLeft;
	}
}
