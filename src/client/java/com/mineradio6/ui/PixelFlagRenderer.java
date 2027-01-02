package com.mineradio6.ui;

import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Renders 15x10 pixel-art country flags with a 1px border
 * and resolves English country names for hover tooltips.
 */
public final class PixelFlagRenderer {
	public static final int FLAG_W = 15;
	public static final int FLAG_H = 10;
	private static final int[] PALETTE = {
			0xFF2B6CF6, 0xFF1DB98A, 0xFFE8483C, 0xFFF5B731,
			0xFF8E24AA, 0xFF00838F, 0xFFD84315, 0xFF2E7D32
	};
	private static final String[] COUNTRY_NAMES = new String[26 * 26];

	private PixelFlagRenderer() {
	}

	public static String getFullCountryName(String countryCode, String apiCountryName) {
		if (apiCountryName != null && apiCountryName.length() > 3) {
			return apiCountryName;
		}
		if (countryCode != null && countryCode.length() == 2) {
			int first = countryCode.charAt(0) - 'A';
			int second = countryCode.charAt(1) - 'A';
			if (first >= 0 && first < 26 && second >= 0 && second < 26) {
				int index = first * 26 + second;
				if (COUNTRY_NAMES[index] == null) {
					String display = Locale.of("", countryCode).getDisplayCountry(Locale.ENGLISH);
					COUNTRY_NAMES[index] = display.isBlank() ? countryCode : display;
				}
				return COUNTRY_NAMES[index];
			}
		}
		return "International";
	}

	public static void drawFlag(GuiGraphicsExtractor g, String countryCode, int x, int y) {
		// RadioBrowserProvider normalizes the code when parsing each result.
		String code = countryCode == null ? "" : countryCode;
		int w = FLAG_W;
		int h = FLAG_H;

		// 1px dark outer border
		g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xCC0A0C10);

		switch (code) {
			case "PH" -> {
				// Philippines: royal blue top, crimson bottom, white hoist triangle, gold sun
				g.fill(x, y, x + w, y + 5, 0xFF0038A8);
				g.fill(x, y + 5, x + w, y + h, 0xFFCE1126);
				for (int row = 0; row < h; row++) {
					int distFromMid = Math.abs(row - 4);
					int triW = Math.max(1, 6 - distFromMid);
					g.fill(x, y + row, x + triW, y + row + 1, 0xFFFFFFFF);
				}
				g.fill(x + 1, y + 4, x + 3, y + 6, 0xFFFCD116);
			}
			case "US" -> {
				// United States: alternating red/white stripes + navy star canton
				for (int r = 0; r < h; r++) {
					g.fill(x, y + r, x + w, y + r + 1, (r % 2 == 0) ? 0xFFB22234 : 0xFFFFFFFF);
				}
				g.fill(x, y, x + 7, y + 6, 0xFF3C3B6E);
				g.fill(x + 1, y + 1, x + 2, y + 2, 0xFFFFFFFF);
				g.fill(x + 4, y + 1, x + 5, y + 2, 0xFFFFFFFF);
				g.fill(x + 2, y + 3, x + 3, y + 4, 0xFFFFFFFF);
				g.fill(x + 5, y + 3, x + 6, y + 4, 0xFFFFFFFF);
				g.fill(x + 1, y + 4, x + 2, y + 5, 0xFFFFFFFF);
			}
			case "RU" -> horizontal3(g, x, y, 0xFFFFFFFF, 0xFF0039A6, 0xFFD52B1E);
			case "DE" -> horizontal3(g, x, y, 0xFF141414, 0xFFDD0000, 0xFFFFCE00);
			case "IN" -> {
				horizontal3(g, x, y, 0xFFFF9933, 0xFFFFFFFF, 0xFF138808);
				g.fill(x + 6, y + 4, x + 9, y + 6, 0xFF000080);
			}
			case "PL" -> horizontal2(g, x, y, 0xFFFFFFFF, 0xFFDC143C);
			case "ID", "MC" -> horizontal2(g, x, y, 0xFFCE1126, 0xFFFFFFFF);
			case "UA" -> horizontal2(g, x, y, 0xFF0057B7, 0xFFFFD700);
			case "JP" -> {
				g.fill(x, y, x + w, y + h, 0xFFFFFFFF);
				g.fill(x + 5, y + 3, x + 10, y + 7, 0xFFBC002D);
				g.fill(x + 6, y + 2, x + 9, y + 8, 0xFFBC002D);
			}
			case "KR" -> {
				g.fill(x, y, x + w, y + h, 0xFFFFFFFF);
				g.fill(x + 5, y + 3, x + 10, y + 5, 0xFFCD2E3A);
				g.fill(x + 5, y + 5, x + 10, y + 7, 0xFF0047A0);
				g.fill(x + 2, y + 2, x + 4, y + 3, 0xFF181818);
				g.fill(x + 11, y + 2, x + 13, y + 3, 0xFF181818);
				g.fill(x + 2, y + 7, x + 4, y + 8, 0xFF181818);
				g.fill(x + 11, y + 7, x + 13, y + 8, 0xFF181818);
			}
			case "GB", "UK" -> {
				g.fill(x, y, x + w, y + h, 0xFF012169);
				// Diagonals
				for (int i = 0; i < 5; i++) {
					g.fill(x + i * 3, y + i * 2, x + i * 3 + 3, y + i * 2 + 2, 0xFFFFFFFF);
					g.fill(x + w - 3 - i * 3, y + i * 2, x + w - i * 3, y + i * 2 + 2, 0xFFFFFFFF);
				}
				// White cross + red St. George cross
				g.fill(x + 5, y, x + 10, y + h, 0xFFFFFFFF);
				g.fill(x, y + 3, x + w, y + 7, 0xFFFFFFFF);
				g.fill(x + 6, y, x + 9, y + h, 0xFFC8102E);
				g.fill(x, y + 4, x + w, y + 6, 0xFFC8102E);
			}
			case "FR" -> vertical3(g, x, y, 0xFF0055A4, 0xFFFFFFFF, 0xFFEF4135);
			case "IT" -> vertical3(g, x, y, 0xFF009246, 0xFFFFFFFF, 0xFFCE2B37);
			case "IE" -> vertical3(g, x, y, 0xFF169B62, 0xFFFFFFFF, 0xFFFF883E);
			case "BE" -> vertical3(g, x, y, 0xFF141414, 0xFFFDDA24, 0xFFEF3340);
			case "RO" -> vertical3(g, x, y, 0xFF002B7F, 0xFFFCD116, 0xFFCE1126);
			case "PE" -> vertical3(g, x, y, 0xFFD91023, 0xFFFFFFFF, 0xFFD91023);
			case "MX" -> {
				vertical3(g, x, y, 0xFF006847, 0xFFFFFFFF, 0xFFCE1126);
				g.fill(x + 6, y + 4, x + 9, y + 6, 0xFF7B4F2A);
			}
			case "CA" -> {
				g.fill(x, y, x + 4, y + h, 0xFFFF0000);
				g.fill(x + 4, y, x + 11, y + h, 0xFFFFFFFF);
				g.fill(x + 11, y, x + w, y + h, 0xFFFF0000);
				g.fill(x + 6, y + 3, x + 9, y + 7, 0xFFFF0000);
				g.fill(x + 7, y + 2, x + 8, y + 8, 0xFFFF0000);
			}
			case "BR" -> {
				g.fill(x, y, x + w, y + h, 0xFF009C3B);
				g.fill(x + 4, y + 2, x + 11, y + 8, 0xFFFFDF00);
				g.fill(x + 2, y + 4, x + 13, y + 6, 0xFFFFDF00);
				g.fill(x + 6, y + 4, x + 9, y + 6, 0xFF002776);
			}
			case "NL" -> horizontal3(g, x, y, 0xFFAE1C28, 0xFFFFFFFF, 0xFF21468B);
			case "AT" -> horizontal3(g, x, y, 0xFFED2939, 0xFFFFFFFF, 0xFFED2939);
			case "HU" -> horizontal3(g, x, y, 0xFFCD2A3E, 0xFFFFFFFF, 0xFF436F4D);
			case "BG" -> horizontal3(g, x, y, 0xFFFFFFFF, 0xFF00966E, 0xFFD62612);
			case "ES" -> {
				g.fill(x, y, x + w, y + 3, 0xFFAA151B);
				g.fill(x, y + 3, x + w, y + 7, 0xFFF1BF00);
				g.fill(x, y + 7, x + w, y + h, 0xFFAA151B);
				g.fill(x + 3, y + 4, x + 5, y + 6, 0xFFAA151B);
			}
			case "AR" -> {
				horizontal3(g, x, y, 0xFF74ACDF, 0xFFFFFFFF, 0xFF74ACDF);
				g.fill(x + 6, y + 4, x + 9, y + 6, 0xFFF6B40E);
			}
			case "CO" -> {
				g.fill(x, y, x + w, y + 5, 0xFFFCD116);
				g.fill(x, y + 5, x + w, y + 8, 0xFF003893);
				g.fill(x, y + 8, x + w, y + h, 0xFFCE1126);
			}
			case "SE" -> nordicCross(g, x, y, 0xFF006AA7, 0xFFFECC00, 0xFFFECC00);
			case "FI" -> nordicCross(g, x, y, 0xFFFFFFFF, 0xFF003580, 0xFF003580);
			case "DK" -> nordicCross(g, x, y, 0xFFC8102E, 0xFFFFFFFF, 0xFFFFFFFF);
			case "NO" -> nordicCross(g, x, y, 0xFFBA0C2F, 0xFFFFFFFF, 0xFF00205B);
			case "CH" -> {
				g.fill(x, y, x + w, y + h, 0xFFFF0000);
				g.fill(x + 6, y + 2, x + 9, y + 8, 0xFFFFFFFF);
				g.fill(x + 4, y + 4, x + 11, y + 6, 0xFFFFFFFF);
			}
			case "TR" -> {
				g.fill(x, y, x + w, y + h, 0xFFE30A17);
				g.fill(x + 4, y + 3, x + 8, y + 7, 0xFFFFFFFF);
				g.fill(x + 5, y + 4, x + 8, y + 6, 0xFFE30A17);
				g.fill(x + 9, y + 4, x + 11, y + 6, 0xFFFFFFFF);
			}
			case "CN" -> {
				g.fill(x, y, x + w, y + h, 0xFFDE2910);
				g.fill(x + 2, y + 2, x + 4, y + 4, 0xFFFFDE00);
				g.fill(x + 5, y + 1, x + 6, y + 2, 0xFFFFDE00);
				g.fill(x + 6, y + 3, x + 7, y + 4, 0xFFFFDE00);
				g.fill(x + 5, y + 5, x + 6, y + 6, 0xFFFFDE00);
			}
			case "VN" -> {
				g.fill(x, y, x + w, y + h, 0xFFDA251D);
				g.fill(x + 6, y + 3, x + 9, y + 7, 0xFFFFFF00);
				g.fill(x + 5, y + 4, x + 10, y + 6, 0xFFFFFF00);
			}
			case "TH" -> {
				g.fill(x, y, x + w, y + 2, 0xFFA51931);
				g.fill(x, y + 2, x + w, y + 3, 0xFFFFFFFF);
				g.fill(x, y + 3, x + w, y + 7, 0xFF2D2A4A);
				g.fill(x, y + 7, x + w, y + 8, 0xFFFFFFFF);
				g.fill(x, y + 8, x + w, y + h, 0xFFA51931);
			}
			case "SG" -> {
				horizontal2(g, x, y, 0xFFEF3340, 0xFFFFFFFF);
				g.fill(x + 2, y + 1, x + 4, y + 4, 0xFFFFFFFF);
				g.fill(x + 3, y + 2, x + 5, y + 3, 0xFFEF3340);
			}
			case "MY" -> {
				for (int r = 0; r < h; r++) {
					g.fill(x, y + r, x + w, y + r + 1, (r % 2 == 0) ? 0xFFCC0001 : 0xFFFFFFFF);
				}
				g.fill(x, y, x + 7, y + 6, 0xFF010066);
				g.fill(x + 2, y + 2, x + 5, y + 4, 0xFFFFCC00);
			}
			case "AU", "NZ" -> {
				g.fill(x, y, x + w, y + h, 0xFF00008B);
				g.fill(x, y, x + 7, y + 5, 0xFFFFFFFF);
				g.fill(x + 2, y, x + 5, y + 5, 0xFFC8102E);
				g.fill(x, y + 2, x + 7, y + 3, 0xFFC8102E);
				int starCol = "NZ".equals(code) ? 0xFFCC142B : 0xFFFFFFFF;
				g.fill(x + 11, y + 2, x + 12, y + 3, starCol);
				g.fill(x + 10, y + 5, x + 11, y + 6, starCol);
				g.fill(x + 12, y + 7, x + 13, y + 8, starCol);
				g.fill(x + 3, y + 7, x + 5, y + 8, 0xFFFFFFFF);
			}
			case "PT" -> {
				g.fill(x, y, x + 6, y + h, 0xFF006600);
				g.fill(x + 6, y, x + w, y + h, 0xFFFF0000);
				g.fill(x + 4, y + 3, x + 8, y + 7, 0xFFFFCC00);
			}
			case "GR" -> {
				for (int r = 0; r < h; r++) {
					g.fill(x, y + r, x + w, y + r + 1, (r % 2 == 0) ? 0xFF0D5EAF : 0xFFFFFFFF);
				}
				g.fill(x, y, x + 6, y + 6, 0xFF0D5EAF);
				g.fill(x + 2, y, x + 4, y + 6, 0xFFFFFFFF);
				g.fill(x, y + 2, x + 6, y + 4, 0xFFFFFFFF);
			}
			case "CZ" -> {
				horizontal2(g, x, y, 0xFFFFFFFF, 0xFFD7141A);
				for (int row = 0; row < h; row++) {
					int triW = Math.max(1, 6 - Math.abs(row - 4));
					g.fill(x, y + row, x + triW, y + row + 1, 0xFF11457E);
				}
			}
			case "CL" -> {
				horizontal2(g, x, y, 0xFFFFFFFF, 0xFFD52B1E);
				g.fill(x, y, x + 6, y + 5, 0xFF0039A6);
				g.fill(x + 2, y + 2, x + 4, y + 3, 0xFFFFFFFF);
			}
			case "ZA" -> {
				g.fill(x, y, x + w, y + 4, 0xFFE03C31);
				g.fill(x, y + 6, x + w, y + h, 0xFF001489);
				g.fill(x, y + 4, x + w, y + 6, 0xFF007749);
				g.fill(x, y + 2, x + 5, y + 8, 0xFF141414);
			}
			case "TW" -> {
				g.fill(x, y, x + w, y + h, 0xFFFE0000);
				g.fill(x, y, x + 7, y + 5, 0xFF000095);
				g.fill(x + 2, y + 1, x + 5, y + 4, 0xFFFFFFFF);
			}
			default -> {
				// Fallback globe icon for unknown or unmapped countries
				if (code.length() == 2) {
					int hCode = Math.abs(code.hashCode());
					int c1 = PALETTE[hCode % PALETTE.length];
					int c2 = 0xFFFFFFFF;
					int c3 = PALETTE[(hCode / 7 + 3) % PALETTE.length];
					if (hCode % 2 == 0) {
						horizontal3(g, x, y, c1, c2, c3);
					} else {
						vertical3(g, x, y, c1, c2, c3);
					}
				} else {
					// World / Globe pixel icon
					g.fill(x, y, x + w, y + h, 0xFF1B4F9C);
					g.fill(x + 3, y + 2, x + 7, y + 6, 0xFF4ADE62);
					g.fill(x + 9, y + 3, x + 13, y + 8, 0xFF4ADE62);
				}
			}
		}

		// Top highlight edge
		g.fill(x, y, x + w, y + 1, 0x22FFFFFF);
	}

	private static void horizontal2(GuiGraphicsExtractor g, int x, int y, int top, int bot) {
		g.fill(x, y, x + FLAG_W, y + 5, top);
		g.fill(x, y + 5, x + FLAG_W, y + FLAG_H, bot);
	}

	private static void horizontal3(GuiGraphicsExtractor g, int x, int y, int c1, int c2, int c3) {
		g.fill(x, y, x + FLAG_W, y + 3, c1);
		g.fill(x, y + 3, x + FLAG_W, y + 7, c2);
		g.fill(x, y + 7, x + FLAG_W, y + FLAG_H, c3);
	}

	private static void vertical3(GuiGraphicsExtractor g, int x, int y, int c1, int c2, int c3) {
		g.fill(x, y, x + 5, y + FLAG_H, c1);
		g.fill(x + 5, y, x + 10, y + FLAG_H, c2);
		g.fill(x + 10, y, x + FLAG_W, y + FLAG_H, c3);
	}

	private static void nordicCross(GuiGraphicsExtractor g, int x, int y, int bg, int outerCross, int innerCross) {
		g.fill(x, y, x + FLAG_W, y + FLAG_H, bg);
		g.fill(x + 4, y, x + 8, y + FLAG_H, outerCross);
		g.fill(x, y + 3, x + FLAG_W, y + 7, outerCross);
		g.fill(x + 5, y, x + 7, y + FLAG_H, innerCross);
		g.fill(x, y + 4, x + FLAG_W, y + 6, innerCross);
	}
}
