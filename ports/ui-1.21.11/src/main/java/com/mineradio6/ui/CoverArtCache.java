package com.mineradio6.ui;

import com.mineradio6.MineRadio6Client;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.RenderPipelines;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/** Client-thread LRU cover art cache for MC 1.21.11. Workers download, crop and downsample off-thread. */
public final class CoverArtCache {
	private record Entry(Identifier textureId, long retryAtNanos) {}

	private static final int TARGET_SIZE = 128;
	private static final int MAX_BYTES = 2 * 1024 * 1024;
	private static final int MAX_CACHE_ENTRIES = 96;
	private static final int MAX_KEY_CHARS = 8 * 1024 * 1024;
	private static final int MAX_PENDING = 12;
	private static final long RETRY_NANOS = Duration.ofSeconds(60).toNanos();

	private static final LinkedHashMap<String, Entry> CACHE = new LinkedHashMap<>(128, 0.75F, true);
	private static final Set<String> PENDING = new HashSet<>();
	private static final AtomicInteger ART_THREADS = new AtomicInteger();
	private static final ExecutorService DOWNLOADS = Executors.newFixedThreadPool(3, r -> {
		Thread t = new Thread(r, "MineRadio6-Art-" + ART_THREADS.getAndIncrement());
		t.setDaemon(true);
		return t;
	});
	private static final ExecutorService THUMBNAILS = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "MineRadio6-Thumbnail");
		t.setDaemon(true);
		return t;
	});
	private static ExecutorService httpExecutor;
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
			byte[] pngBytes = null;
			try {
				pngBytes = decodeToSquarePng(imageUrl);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (Exception e) {
				MineRadio6Client.LOGGER.debug("Cover art unavailable ({})", e.getClass().getSimpleName());
			}
			byte[] result = pngBytes;
			client.execute(() -> finish(client, imageUrl, result));
		});
		return null;
	}

	public static boolean drawCover(GuiGraphics g, String imageUrl, int x, int y, int size, float alpha) {
		Identifier tex = getOrRequest(imageUrl);
		if (tex == null) {
			return false;
		}
		int color = (Math.max(0, Math.min(255, Math.round(alpha * 255.0F))) << 24) | 0xFFFFFF;
		g.blit(RenderPipelines.GUI_TEXTURED, tex, x, y, 0.0F, 0.0F, size, size, size, size, color);
		return true;
	}

	private static void finish(Minecraft client, String url, byte[] pngBytes) {
		if (closed || !PENDING.remove(url)) {
			return;
		}
		var textures = client.getTextureManager();
		Identifier id = null;
		if (pngBytes != null) {
			id = Identifier.fromNamespaceAndPath(MineRadio6Client.MOD_ID, "cover_" + nextId++);
			final String texLabel = "mineradio6_cover_" + id.getPath();
			NativeImage image = null;
			try {
				image = NativeImage.read(new ByteArrayInputStream(pngBytes));
				DynamicTexture dynTex = new DynamicTexture(() -> texLabel, image);
				textures.register(id, dynTex);
			} catch (Exception e) {
				if (image != null) {
					image.close();
				}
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
			Iterator<Map.Entry<String, Entry>> it = CACHE.entrySet().iterator();
			if (!it.hasNext()) {
				break;
			}
			Map.Entry<String, Entry> oldest = it.next();
			it.remove();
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
		if (httpExecutor != null) {
			httpExecutor.shutdownNow();
		}
		if (client != null && client.getTextureManager() != null) {
			for (Entry entry : CACHE.values()) {
				if (entry.textureId() != null) {
					client.getTextureManager().release(entry.textureId());
				}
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
			httpExecutor = Executors.newCachedThreadPool(r -> {
				Thread t = new Thread(r, "MineRadio6-ArtHTTP");
				t.setDaemon(true);
				return t;
			});
			http = HttpClient.newBuilder()
					.connectTimeout(Duration.ofSeconds(6))
					.followRedirects(HttpClient.Redirect.NORMAL)
					.executor(httpExecutor)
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
		var response = http().send(request, info -> new LimitedBytesSubscriber(MAX_BYTES));
		if (response.statusCode() != 200) {
			throw new IOException("HTTP " + response.statusCode());
		}
		return response.body();
	}

	private static byte[] decodeToSquarePng(String imageUrl) throws IOException, InterruptedException {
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
		ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
		ImageIO.write(square, "png", baos);
		return baos.toByteArray();
	}

	private static final class LimitedBytesSubscriber implements HttpResponse.BodySubscriber<byte[]> {
		private final int maxBytes;
		private final ByteArrayOutputStream out = new ByteArrayOutputStream();
		private final CompletableFuture<byte[]> future = new CompletableFuture<>();
		private Flow.Subscription subscription;
		private int total;

		LimitedBytesSubscriber(int maxBytes) {
			this.maxBytes = maxBytes;
		}

		@Override
		public CompletionStage<byte[]> getBody() {
			return this.future;
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			this.subscription = subscription;
			subscription.request(Long.MAX_VALUE);
		}

		@Override
		public void onNext(List<ByteBuffer> items) {
			for (ByteBuffer buf : items) {
				int rem = buf.remaining();
				if (this.total + rem > this.maxBytes) {
					if (this.subscription != null) {
						this.subscription.cancel();
					}
					this.future.completeExceptionally(new IOException("Response exceeded " + this.maxBytes + " bytes"));
					return;
				}
				byte[] chunk = new byte[rem];
				buf.get(chunk);
				this.out.write(chunk, 0, rem);
				this.total += rem;
			}
		}

		@Override
		public void onError(Throwable throwable) {
			this.future.completeExceptionally(throwable);
		}

		@Override
		public void onComplete() {
			this.future.complete(this.out.toByteArray());
		}
	}
}
