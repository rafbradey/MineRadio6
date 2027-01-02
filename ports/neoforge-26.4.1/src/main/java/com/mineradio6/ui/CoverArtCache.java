package com.mineradio6.ui;

import com.mineradio6.MineRadio6Client;
import com.mojang.blaze3d.platform.NativeImage;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.texture.MipmapStrategy;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.renderer.texture.TextureProvider2d;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

/** Client-thread LRU. Workers only download, decode and downsample pixels. */
public final class CoverArtCache {
	private record Entry(Identifier textureId, long retryAtNanos) {}

	private static final int TARGET_SIZE = 128;
	private static final int MAX_BYTES = 2 * 1024 * 1024;
	private static final int MAX_CACHE_ENTRIES = 96;
	private static final int MAX_KEY_CHARS = 8 * 1024 * 1024; // data URIs can be several MiB each
	private static final int MAX_PENDING = 12;
	private static final long RETRY_NANOS = Duration.ofSeconds(60).toNanos();

	private static final LinkedHashMap<String, Entry> CACHE = new LinkedHashMap<>(128, 0.75F, true);
	private static final Set<String> PENDING = new HashSet<>();
	private static final ExecutorService DOWNLOADS = Executors.newFixedThreadPool(3,
			Thread.ofPlatform().name("MineRadio6-Art-", 0).daemon().factory());
	// Keep the desktop thumbnail responsive even when a page of station logos times out.
	private static final ExecutorService THUMBNAILS = Executors.newSingleThreadExecutor(
			Thread.ofPlatform().name("MineRadio6-Thumbnail").daemon().factory());
	private static HttpClient http;
	private static boolean closed;
	private static int keyChars;
	private static long nextId;

	private CoverArtCache() {}

	public static Identifier getOrRequest(String imageUrl) {
		if (closed || imageUrl == null || imageUrl.isBlank() || imageUrl.length() > MAX_BYTES * 4 / 3 + 128) {
			return null;
		}
		Entry existing = CACHE.get(imageUrl);
		if (existing != null && (existing.textureId() != null || System.nanoTime() - existing.retryAtNanos() < 0)) {
			return existing.textureId();
		}

		boolean local = imageUrl.startsWith("data:") || imageUrl.startsWith("file:");
		if (PENDING.size() >= MAX_PENDING + (local ? 2 : 0) || !PENDING.add(imageUrl)) {
			return null;
		}
		Minecraft client = Minecraft.getInstance();
		(local ? THUMBNAILS : DOWNLOADS).execute(() -> {
			int[] pixels = null;
			try {
				pixels = decode(imageUrl);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (Exception e) {
				// Never log a data URI, signed artwork URL or a local file path.
				MineRadio6Client.LOGGER.debug("Cover art unavailable ({})", e.getClass().getSimpleName());
			}
			int[] result = pixels;
			client.execute(() -> finish(client, imageUrl, result));
		});
		return null;
	}

	public static boolean drawCover(GuiGraphicsExtractor g, String imageUrl, int x, int y, int size, int argbTint) {
		Identifier tex = getOrRequest(imageUrl);
		if (tex == null) {
			return false;
		}
		g.blit(GuiPipeline.TEXTURED, tex, x, y, 0.0F, 0.0F, size, size, size, size, argbTint);
		return true;
	}

	private static void finish(Minecraft client, String url, int[] pixels) {
		if (closed || !PENDING.remove(url)) {
			return;
		}

		var textures = client.getTextureManager();
		Identifier id = null;
		if (pixels != null) {
			// URL hash collisions must never overwrite another live texture.
			id = Identifier.fromNamespaceAndPath(MineRadio6Client.MOD_ID, "cover_" + nextId++);
			try {
				textures.registerProvider(id, new CoverTexture(pixels));
			} catch (RuntimeException e) {
				textures.release(id);
				id = null;
				MineRadio6Client.LOGGER.warn("Failed to register cover texture", e);
			}
		}
		Entry entry = new Entry(id, id == null ? System.nanoTime() + RETRY_NANOS : 0L);
		if (CACHE.put(url, entry) == null) {
			keyChars += url.length();
		}
		while (CACHE.size() > MAX_CACHE_ENTRIES || keyChars > MAX_KEY_CHARS) {
			var oldest = CACHE.pollFirstEntry();
			keyChars -= oldest.getKey().length();
			Identifier evicted = oldest.getValue().textureId();
			if (evicted != null) {
				textures.release(evicted);
			}
		}
	}

	public static synchronized void shutdown(Minecraft client) {
		closed = true;
		DOWNLOADS.shutdownNow();
		THUMBNAILS.shutdownNow();
		if (http != null) {
			http.shutdownNow();
		}
		for (Entry entry : CACHE.values()) {
			if (entry.textureId() != null) {
				client.getTextureManager().release(entry.textureId());
			}
		}
		CACHE.clear();
		PENDING.clear();
		keyChars = 0;
	}

	private static synchronized HttpClient http() throws InterruptedException {
		if (closed) {
			throw new InterruptedException();
		}
		if (http == null) {
			http = HttpClient.newBuilder()
					.connectTimeout(Duration.ofSeconds(6))
					.followRedirects(HttpClient.Redirect.NORMAL)
					.build();
		}
		return http;
	}

	private static byte[] loadImageBytes(String url) throws IOException, InterruptedException {
		if (url.startsWith("data:")) {
			int comma = url.indexOf(',');
			if (comma < 0 || comma > 128 || !url.startsWith(";base64", comma - 7)
					|| url.length() - comma - 1 > ((MAX_BYTES + 2) / 3) * 4) {
				throw new IOException("Unsupported or oversized inline cover");
			}
			return Base64.getDecoder().decode(url.substring(comma + 1));
		}
		URI uri = URI.create(url);
		if (url.startsWith("file:")) {
			Path path = Path.of(uri);
			if (uri.getAuthority() != null || !Files.isRegularFile(path)) {
				throw new IOException("Invalid local cover");
			}
			try (var input = Files.newInputStream(path)) {
				return input.readNBytes(MAX_BYTES + 1);
			}
		}
		HttpRequest request = HttpRequest.newBuilder(uri)
				.timeout(Duration.ofSeconds(8))
				.header("User-Agent", "MineRadio6/1.0")
				.GET().build();
		var response = http().send(request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_BYTES));
		if (response.statusCode() != 200) {
			throw new IOException("HTTP " + response.statusCode());
		}
		return response.body();
	}

	/** Decode into packed RGBA once. Avoid re-encoding a PNG and decoding it on the render thread. */
	static int[] decode(String imageUrl) throws IOException, InterruptedException {
		byte[] bytes = loadImageBytes(imageUrl);
		if (bytes.length == 0 || bytes.length > MAX_BYTES) {
			throw new IOException("Invalid cover size");
		}
		BufferedImage source;
		try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
			var readers = ImageIO.getImageReaders(stream);
			if (!readers.hasNext()) {
				throw new IOException("Unknown image format");
			}
			var reader = readers.next();
			try {
				reader.setInput(stream, true, true);
				int w = reader.getWidth(0);
				int h = reader.getHeight(0);
				if (w <= 0 || h <= 0 || w > 8192 || h > 8192 || (long) w * h > 16_777_216L) {
					throw new IOException("Invalid cover dimensions");
				}
				int side = Math.min(w, h);
				int sample = Math.max(1, side / (2 * TARGET_SIZE));
				var params = reader.getDefaultReadParam();
				params.setSourceRegion(new Rectangle((w - side) / 2, (h - side) / 2, side, side));
				params.setSourceSubsampling(sample, sample, 0, 0);
				source = reader.read(0, params);
			} finally {
				reader.dispose();
			}
		}

		BufferedImage square = new BufferedImage(TARGET_SIZE, TARGET_SIZE, BufferedImage.TYPE_INT_ARGB);
		Graphics2D graphics = square.createGraphics();
		try {
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
			graphics.drawImage(source, 0, 0, TARGET_SIZE, TARGET_SIZE, null);
		} finally {
			graphics.dispose();
		}
		int[] rgba = ((DataBufferInt) square.getRaster().getDataBuffer()).getData();
		for (int i = 0; i < rgba.length; i++) {
			rgba[i] = Integer.rotateLeft(rgba[i], 8);
		}
		return rgba;
	}

	// 26.4.1 uses reloadable providers. TextureManager closes TextureContents (including
	// the NativeImage) after each upload, and release(id) closes the resulting GPU handle.
	private static final class CoverTexture extends TextureProvider2d {
		private static final TextureMetadataSection METADATA = new TextureMetadataSection(false, true, MipmapStrategy.AUTO, 0F);
		private final int[] rgba;

		CoverTexture(int[] rgba) {
			this.rgba = rgba;
		}

		@Override
		public TextureContents prepareState(ResourceManager resources, Identifier id) {
			NativeImage image = new NativeImage(TARGET_SIZE, TARGET_SIZE, false);
			try {
				image.getPixelBytes().order(ByteOrder.BIG_ENDIAN).asIntBuffer().put(this.rgba);
				return new TextureContents(image, METADATA);
			} catch (RuntimeException | Error e) {
				image.close();
				throw e;
			}
		}
	}
}
