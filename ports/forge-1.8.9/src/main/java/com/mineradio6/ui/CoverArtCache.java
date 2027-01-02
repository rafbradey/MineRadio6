package com.mineradio6.ui;

import com.mineradio6.provider.HttpUtil;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.ResourceLocation;

/**
 * Async album cover & station logo texture cache for MC 1.8.9.
 * Supports HTTP/HTTPS URLs and data:image/...;base64,... URIs from Spotify Desktop Free mode.
 */
public final class CoverArtCache {
	private static final int MAX_ENTRIES = 128;
	private static final int MAX_BYTES = 2 * 1024 * 1024;
	private static final int TARGET_SIZE = 128;

	private static final Map<String, ResourceLocation> LOADED = new ConcurrentHashMap<String, ResourceLocation>();
	private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
	private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();
	private static final AtomicInteger COUNTER = new AtomicInteger();

	private static final ExecutorService LOADER = Executors.newFixedThreadPool(2, new ThreadFactory() {
		@Override
		public Thread newThread(Runnable r) {
			Thread t = new Thread(r, "MineRadio6-ArtLoader");
			t.setDaemon(true);
			return t;
		}
	});

	private CoverArtCache() {
	}

	public static ResourceLocation getOrRequest(final String url) {
		if (url == null || url.trim().isEmpty()) {
			return null;
		}
		final String trimmed = url.trim();
		ResourceLocation cached = LOADED.get(trimmed);
		if (cached != null) {
			return cached;
		}
		if (FAILED.contains(trimmed) || LOADED.size() >= MAX_ENTRIES) {
			return null;
		}
		if (IN_FLIGHT.add(trimmed)) {
			LOADER.execute(new Runnable() {
				@Override
				public void run() {
					fetchAndRegister(trimmed);
				}
			});
		}
		return null;
	}

	public static boolean drawCover(String url, int x, int y, int size, int argbColor) {
		ResourceLocation tex = getOrRequest(url);
		if (tex == null) {
			return false;
		}
		GuiDraw.drawTexturedRect(tex, x, y, size, size, argbColor);
		return true;
	}

	private static void fetchAndRegister(final String url) {
		try {
			byte[] bytes;
			if (url.startsWith("data:image/")) {
				int comma = url.indexOf(',');
				if (comma < 0) {
					FAILED.add(url);
					return;
				}
				bytes = Base64.getDecoder().decode(url.substring(comma + 1));
			} else if (url.startsWith("http://") || url.startsWith("https://")) {
				bytes = HttpUtil.getBytes(url, 6000, MAX_BYTES);
			} else {
				FAILED.add(url);
				return;
			}
			if (bytes == null || bytes.length == 0) {
				FAILED.add(url);
				return;
			}
			BufferedImage raw = ImageIO.read(new ByteArrayInputStream(bytes));
			if (raw == null) {
				FAILED.add(url);
				return;
			}
			final BufferedImage square = toSquareRgba(raw, TARGET_SIZE);
			Minecraft mc = Minecraft.getMinecraft();
			if (mc != null) {
				mc.addScheduledTask(new Runnable() {
					@Override
					public void run() {
						try {
							DynamicTexture dyn = new DynamicTexture(square);
							ResourceLocation loc = Minecraft.getMinecraft().getTextureManager()
									.getDynamicTextureLocation("mr6_cover_" + COUNTER.incrementAndGet(), dyn);
							LOADED.put(url, loc);
						} catch (Exception e) {
							FAILED.add(url);
						}
					}
				});
			}
		} catch (Exception e) {
			FAILED.add(url);
		} finally {
			IN_FLIGHT.remove(url);
		}
	}

	private static BufferedImage toSquareRgba(BufferedImage src, int targetSize) {
		int sw = src.getWidth();
		int sh = src.getHeight();
		int side = Math.min(sw, sh);
		int sx = (sw - side) / 2;
		int sy = (sh - side) / 2;
		BufferedImage out = new BufferedImage(targetSize, targetSize, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g2 = out.createGraphics();
		g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g2.drawImage(src, 0, 0, targetSize, targetSize, sx, sy, sx + side, sy + side, null);
		g2.dispose();
		return out;
	}
}
