package com.mineradio6.ui;

/** Checks all Free mode bands including the two button variants, status text and the card dots. */
public final class RadioLayoutTest {
	public static void run() {
		int layouts = 0;
		int shortLayouts = 0;
		for (int scale = 1; scale <= 4; scale++) {
			for (int width : new int[] { 320, 440, 640, 800, 1280, 1366, 1600, 1920, 2560, 3840 }) {
				for (int height = 240; height <= 2160; height += 4) {
					var ui = RadioLayout.fit((width + scale - 1) / scale, (height + scale - 1) / scale, scale);
					assert ui.width() >= 440 && ui.height() >= 240 : ui;
					assert ui.nowPlayingY() >= ui.top() + ui.tileSize() + 4 : ui;
					assert ui.volumeY() >= ui.nowPlayingY() + (ui.compact() ? 45 : 52) : ui;
					assert ui.controlsY() >= ui.volumeY() + 14 + 4 : ui;
					int bottom = ui.controlsY() + 24 + 9;
					assert bottom + 4 <= ui.hintY() : ui;
					assert bottom + 4 <= ui.height() - (ui.compact() ? 18 : 22) : ui;
					if (ui.showCard(false, true)) {
						assert ui.height() - 83 >= bottom + 4 || ui.width() - 188 >= ui.width() / 2 + 168 : ui;
					}
					if (ui.compact()) shortLayouts++;
					layouts++;
				}
			}
		}
		assert shortLayouts > 0;
		System.out.println("Free mode layout checks passed for " + layouts + " windows, including " + shortLayouts + " compact.");
	}
}
