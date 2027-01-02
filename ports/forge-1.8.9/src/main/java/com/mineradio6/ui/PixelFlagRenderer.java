package com.mineradio6.ui;

import java.util.Locale;

/**
 * Renders 15x10 pixel-art country flags for MC 1.8.9.
 */
public final class PixelFlagRenderer {
	public static final int FLAG_W = 15;
	public static final int FLAG_H = 10;

	private PixelFlagRenderer() {
	}

	public static String getFullCountryName(String countryCode, String apiCountryName) {
		if (apiCountryName != null && !apiCountryName.trim().isEmpty()) {
			String cleaned = apiCountryName.trim();
			if (cleaned.length() > 3) {
				return cleaned;
			}
		}
		if (countryCode != null && countryCode.length() == 2) {
			String code = countryCode.toUpperCase(Locale.ROOT);
			String display = new Locale("", code).getDisplayCountry(Locale.ENGLISH);
			if (display != null && !display.trim().isEmpty() && !display.equalsIgnoreCase(code)) {
				return display;
			}
			return code;
		}
		return "International";
	}

	public static void drawFlag(String countryCode, int x, int y) {
		String code = countryCode == null ? "" : countryCode.trim().toUpperCase(Locale.ROOT);
		int w = FLAG_W;
		int h = FLAG_H;

		GuiDraw.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xCC0A0C10);

		if ("PH".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + 5, 0xFF0038A8);
			GuiDraw.fill(x, y + 5, x + w, y + h, 0xFFCE1126);
			for (int row = 0; row < h; row++) {
				int triW = Math.max(1, 6 - Math.abs(row - 4));
				GuiDraw.fill(x, y + row, x + triW, y + row + 1, 0xFFFFFFFF);
			}
			GuiDraw.fill(x + 1, y + 4, x + 3, y + 6, 0xFFFCD116);
		} else if ("US".equals(code)) {
			for (int r = 0; r < h; r++) {
				GuiDraw.fill(x, y + r, x + w, y + r + 1, (r % 2 == 0) ? 0xFFB22234 : 0xFFFFFFFF);
			}
			GuiDraw.fill(x, y, x + 7, y + 6, 0xFF3C3B6E);
			GuiDraw.fill(x + 1, y + 1, x + 2, y + 2, 0xFFFFFFFF);
			GuiDraw.fill(x + 4, y + 1, x + 5, y + 2, 0xFFFFFFFF);
			GuiDraw.fill(x + 2, y + 3, x + 3, y + 4, 0xFFFFFFFF);
			GuiDraw.fill(x + 5, y + 3, x + 6, y + 4, 0xFFFFFFFF);
			GuiDraw.fill(x + 1, y + 4, x + 2, y + 5, 0xFFFFFFFF);
		} else if ("RU".equals(code)) {
			horizontal3(x, y, 0xFFFFFFFF, 0xFF0039A6, 0xFFD52B1E);
		} else if ("DE".equals(code)) {
			horizontal3(x, y, 0xFF141414, 0xFFDD0000, 0xFFFFCE00);
		} else if ("IN".equals(code)) {
			horizontal3(x, y, 0xFFFF9933, 0xFFFFFFFF, 0xFF138808);
			GuiDraw.fill(x + 6, y + 4, x + 9, y + 6, 0xFF000080);
		} else if ("PL".equals(code)) {
			horizontal2(x, y, 0xFFFFFFFF, 0xFFDC143C);
		} else if ("ID".equals(code) || "MC".equals(code)) {
			horizontal2(x, y, 0xFFCE1126, 0xFFFFFFFF);
		} else if ("UA".equals(code)) {
			horizontal2(x, y, 0xFF0057B7, 0xFFFFD700);
		} else if ("JP".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFFFFFFFF);
			GuiDraw.fill(x + 5, y + 3, x + 10, y + 7, 0xFFBC002D);
			GuiDraw.fill(x + 6, y + 2, x + 9, y + 8, 0xFFBC002D);
		} else if ("KR".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFFFFFFFF);
			GuiDraw.fill(x + 5, y + 3, x + 10, y + 5, 0xFFCD2E3A);
			GuiDraw.fill(x + 5, y + 5, x + 10, y + 7, 0xFF0047A0);
			GuiDraw.fill(x + 2, y + 2, x + 4, y + 3, 0xFF181818);
			GuiDraw.fill(x + 11, y + 2, x + 13, y + 3, 0xFF181818);
			GuiDraw.fill(x + 2, y + 7, x + 4, y + 8, 0xFF181818);
			GuiDraw.fill(x + 11, y + 7, x + 13, y + 8, 0xFF181818);
		} else if ("GB".equals(code) || "UK".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFF012169);
			for (int i = 0; i < 5; i++) {
				GuiDraw.fill(x + i * 3, y + i * 2, x + i * 3 + 3, y + i * 2 + 2, 0xFFFFFFFF);
				GuiDraw.fill(x + w - 3 - i * 3, y + i * 2, x + w - i * 3, y + i * 2 + 2, 0xFFFFFFFF);
			}
			GuiDraw.fill(x + 5, y, x + 10, y + h, 0xFFFFFFFF);
			GuiDraw.fill(x, y + 3, x + w, y + 7, 0xFFFFFFFF);
			GuiDraw.fill(x + 6, y, x + 9, y + h, 0xFFC8102E);
			GuiDraw.fill(x, y + 4, x + w, y + 6, 0xFFC8102E);
		} else if ("FR".equals(code)) {
			vertical3(x, y, 0xFF0055A4, 0xFFFFFFFF, 0xFFEF4135);
		} else if ("IT".equals(code)) {
			vertical3(x, y, 0xFF009246, 0xFFFFFFFF, 0xFFCE2B37);
		} else if ("IE".equals(code)) {
			vertical3(x, y, 0xFF169B62, 0xFFFFFFFF, 0xFFFF883E);
		} else if ("BE".equals(code)) {
			vertical3(x, y, 0xFF141414, 0xFFFDDA24, 0xFFEF3340);
		} else if ("RO".equals(code)) {
			vertical3(x, y, 0xFF002B7F, 0xFFFCD116, 0xFFCE1126);
		} else if ("PE".equals(code)) {
			vertical3(x, y, 0xFFD91023, 0xFFFFFFFF, 0xFFD91023);
		} else if ("MX".equals(code)) {
			vertical3(x, y, 0xFF006847, 0xFFFFFFFF, 0xFFCE1126);
			GuiDraw.fill(x + 6, y + 4, x + 9, y + 6, 0xFF7B4F2A);
		} else if ("CA".equals(code)) {
			GuiDraw.fill(x, y, x + 4, y + h, 0xFFFF0000);
			GuiDraw.fill(x + 4, y, x + 11, y + h, 0xFFFFFFFF);
			GuiDraw.fill(x + 11, y, x + w, y + h, 0xFFFF0000);
			GuiDraw.fill(x + 6, y + 3, x + 9, y + 7, 0xFFFF0000);
			GuiDraw.fill(x + 7, y + 2, x + 8, y + 8, 0xFFFF0000);
		} else if ("BR".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFF009C3B);
			GuiDraw.fill(x + 4, y + 2, x + 11, y + 8, 0xFFFFDF00);
			GuiDraw.fill(x + 2, y + 4, x + 13, y + 6, 0xFFFFDF00);
			GuiDraw.fill(x + 6, y + 4, x + 9, y + 6, 0xFF002776);
		} else if ("NL".equals(code)) {
			horizontal3(x, y, 0xFFAE1C28, 0xFFFFFFFF, 0xFF21468B);
		} else if ("AT".equals(code)) {
			horizontal3(x, y, 0xFFED2939, 0xFFFFFFFF, 0xFFED2939);
		} else if ("HU".equals(code)) {
			horizontal3(x, y, 0xFFCD2A3E, 0xFFFFFFFF, 0xFF436F4D);
		} else if ("BG".equals(code)) {
			horizontal3(x, y, 0xFFFFFFFF, 0xFF00966E, 0xFFD62612);
		} else if ("ES".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + 3, 0xFFAA151B);
			GuiDraw.fill(x, y + 3, x + w, y + 7, 0xFFF1BF00);
			GuiDraw.fill(x, y + 7, x + w, y + h, 0xFFAA151B);
			GuiDraw.fill(x + 3, y + 4, x + 5, y + 6, 0xFFAA151B);
		} else if ("AR".equals(code)) {
			horizontal3(x, y, 0xFF74ACDF, 0xFFFFFFFF, 0xFF74ACDF);
			GuiDraw.fill(x + 6, y + 4, x + 9, y + 6, 0xFFF6B40E);
		} else if ("CO".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + 5, 0xFFFCD116);
			GuiDraw.fill(x, y + 5, x + w, y + 8, 0xFF003893);
			GuiDraw.fill(x, y + 8, x + w, y + h, 0xFFCE1126);
		} else if ("SE".equals(code)) {
			nordicCross(x, y, 0xFF006AA7, 0xFFFECC00, 0xFFFECC00);
		} else if ("FI".equals(code)) {
			nordicCross(x, y, 0xFFFFFFFF, 0xFF003580, 0xFF003580);
		} else if ("DK".equals(code)) {
			nordicCross(x, y, 0xFFC8102E, 0xFFFFFFFF, 0xFFFFFFFF);
		} else if ("NO".equals(code)) {
			nordicCross(x, y, 0xFFBA0C2F, 0xFFFFFFFF, 0xFF00205B);
		} else if ("CH".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFFFF0000);
			GuiDraw.fill(x + 6, y + 2, x + 9, y + 8, 0xFFFFFFFF);
			GuiDraw.fill(x + 4, y + 4, x + 11, y + 6, 0xFFFFFFFF);
		} else if ("TR".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFFE30A17);
			GuiDraw.fill(x + 4, y + 3, x + 8, y + 7, 0xFFFFFFFF);
			GuiDraw.fill(x + 5, y + 4, x + 8, y + 6, 0xFFE30A17);
			GuiDraw.fill(x + 9, y + 4, x + 11, y + 6, 0xFFFFFFFF);
		} else if ("CN".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFFDE2910);
			GuiDraw.fill(x + 2, y + 2, x + 4, y + 4, 0xFFFFDE00);
			GuiDraw.fill(x + 5, y + 1, x + 6, y + 2, 0xFFFFDE00);
			GuiDraw.fill(x + 6, y + 3, x + 7, y + 4, 0xFFFFDE00);
			GuiDraw.fill(x + 5, y + 5, x + 6, y + 6, 0xFFFFDE00);
		} else if ("VN".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFFDA251D);
			GuiDraw.fill(x + 6, y + 3, x + 9, y + 7, 0xFFFFFF00);
			GuiDraw.fill(x + 5, y + 4, x + 10, y + 6, 0xFFFFFF00);
		} else if ("TH".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + 2, 0xFFA51931);
			GuiDraw.fill(x, y + 2, x + w, y + 3, 0xFFFFFFFF);
			GuiDraw.fill(x, y + 3, x + w, y + 7, 0xFF2D2A4A);
			GuiDraw.fill(x, y + 7, x + w, y + 8, 0xFFFFFFFF);
			GuiDraw.fill(x, y + 8, x + w, y + h, 0xFFA51931);
		} else if ("SG".equals(code)) {
			horizontal2(x, y, 0xFFEF3340, 0xFFFFFFFF);
			GuiDraw.fill(x + 2, y + 1, x + 4, y + 4, 0xFFFFFFFF);
			GuiDraw.fill(x + 3, y + 2, x + 5, y + 3, 0xFFEF3340);
		} else if ("MY".equals(code)) {
			for (int r = 0; r < h; r++) {
				GuiDraw.fill(x, y + r, x + w, y + r + 1, (r % 2 == 0) ? 0xFFCC0001 : 0xFFFFFFFF);
			}
			GuiDraw.fill(x, y, x + 7, y + 6, 0xFF010066);
			GuiDraw.fill(x + 2, y + 2, x + 5, y + 4, 0xFFFFCC00);
		} else if ("AU".equals(code) || "NZ".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFF00008B);
			GuiDraw.fill(x, y, x + 7, y + 5, 0xFFFFFFFF);
			GuiDraw.fill(x + 2, y, x + 5, y + 5, 0xFFC8102E);
			GuiDraw.fill(x, y + 2, x + 7, y + 3, 0xFFC8102E);
			int starCol = "NZ".equals(code) ? 0xFFCC142B : 0xFFFFFFFF;
			GuiDraw.fill(x + 11, y + 2, x + 12, y + 3, starCol);
			GuiDraw.fill(x + 10, y + 5, x + 11, y + 6, starCol);
			GuiDraw.fill(x + 12, y + 7, x + 13, y + 8, starCol);
			GuiDraw.fill(x + 3, y + 7, x + 5, y + 8, 0xFFFFFFFF);
		} else if ("PT".equals(code)) {
			GuiDraw.fill(x, y, x + 6, y + h, 0xFF006600);
			GuiDraw.fill(x + 6, y, x + w, y + h, 0xFFFF0000);
			GuiDraw.fill(x + 4, y + 3, x + 8, y + 7, 0xFFFFCC00);
		} else if ("GR".equals(code)) {
			for (int r = 0; r < h; r++) {
				GuiDraw.fill(x, y + r, x + w, y + r + 1, (r % 2 == 0) ? 0xFF0D5EAF : 0xFFFFFFFF);
			}
			GuiDraw.fill(x, y, x + 6, y + 6, 0xFF0D5EAF);
			GuiDraw.fill(x + 2, y, x + 4, y + 6, 0xFFFFFFFF);
			GuiDraw.fill(x, y + 2, x + 6, y + 4, 0xFFFFFFFF);
		} else if ("CZ".equals(code)) {
			horizontal2(x, y, 0xFFFFFFFF, 0xFFD7141A);
			for (int row = 0; row < h; row++) {
				int triW = Math.max(1, 6 - Math.abs(row - 4));
				GuiDraw.fill(x, y + row, x + triW, y + row + 1, 0xFF11457E);
			}
		} else if ("CL".equals(code)) {
			horizontal2(x, y, 0xFFFFFFFF, 0xFFD52B1E);
			GuiDraw.fill(x, y, x + 6, y + 5, 0xFF0039A6);
			GuiDraw.fill(x + 2, y + 2, x + 4, y + 3, 0xFFFFFFFF);
		} else if ("ZA".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + 4, 0xFFE03C31);
			GuiDraw.fill(x, y + 6, x + w, y + h, 0xFF001489);
			GuiDraw.fill(x, y + 4, x + w, y + 6, 0xFF007749);
			GuiDraw.fill(x, y + 2, x + 5, y + 8, 0xFF141414);
		} else if ("TW".equals(code)) {
			GuiDraw.fill(x, y, x + w, y + h, 0xFFFE0000);
			GuiDraw.fill(x, y, x + 7, y + 5, 0xFF000095);
			GuiDraw.fill(x + 2, y + 1, x + 5, y + 4, 0xFFFFFFFF);
		} else {
			if (code.length() == 2) {
				int hCode = Math.abs(code.hashCode());
				int[] palette = {
						0xFF2B6CF6, 0xFF1DB98A, 0xFFE8483C, 0xFFF5B731,
						0xFF8E24AA, 0xFF00838F, 0xFFD84315, 0xFF2E7D32
				};
				int c1 = palette[hCode % palette.length];
				int c2 = 0xFFFFFFFF;
				int c3 = palette[(hCode / 7 + 3) % palette.length];
				if (hCode % 2 == 0) {
					horizontal3(x, y, c1, c2, c3);
				} else {
					vertical3(x, y, c1, c2, c3);
				}
			} else {
				GuiDraw.fill(x, y, x + w, y + h, 0xFF1B4F9C);
				GuiDraw.fill(x + 3, y + 2, x + 7, y + 6, 0xFF4ADE62);
				GuiDraw.fill(x + 9, y + 3, x + 13, y + 8, 0xFF4ADE62);
			}
		}

		GuiDraw.fill(x, y, x + w, y + 1, 0x22FFFFFF);
	}

	private static void horizontal2(int x, int y, int top, int bot) {
		GuiDraw.fill(x, y, x + FLAG_W, y + 5, top);
		GuiDraw.fill(x, y + 5, x + FLAG_W, y + FLAG_H, bot);
	}

	private static void horizontal3(int x, int y, int c1, int c2, int c3) {
		GuiDraw.fill(x, y, x + FLAG_W, y + 3, c1);
		GuiDraw.fill(x, y + 3, x + FLAG_W, y + 7, c2);
		GuiDraw.fill(x, y + 7, x + FLAG_W, y + FLAG_H, c3);
	}

	private static void vertical3(int x, int y, int c1, int c2, int c3) {
		GuiDraw.fill(x, y, x + 5, y + FLAG_H, c1);
		GuiDraw.fill(x + 5, y, x + 10, y + FLAG_H, c2);
		GuiDraw.fill(x + 10, y, x + FLAG_W, y + FLAG_H, c3);
	}

	private static void nordicCross(int x, int y, int bg, int outerCross, int innerCross) {
		GuiDraw.fill(x, y, x + FLAG_W, y + FLAG_H, bg);
		GuiDraw.fill(x + 4, y, x + 8, y + FLAG_H, outerCross);
		GuiDraw.fill(x, y + 3, x + FLAG_W, y + 7, outerCross);
		GuiDraw.fill(x + 5, y, x + 7, y + FLAG_H, innerCross);
		GuiDraw.fill(x, y + 4, x + FLAG_W, y + 6, innerCross);
	}
}
