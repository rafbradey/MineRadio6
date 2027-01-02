package com.mineradio6.ui;

import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Base64;
import javax.imageio.ImageIO;

/** Headless fixtures for the worker's image decoder and the HUD's toast lifecycle. */
public final class CoverArtCacheTest {
	public static void main(String[] args) throws Exception {
		BufferedImage source = new BufferedImage(1024, 512, BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < source.getHeight(); y++) {
			for (int x = 0; x < source.getWidth(); x++) {
				source.setRGB(x, y, x < 256 || x >= 768 ? 0xFFFF0000 : 0xFF123456);
			}
		}
		byte[] png = png(source);
		String inline = dataUri(png);
		int[] pixels = CoverArtCache.decode(inline);
		assert pixels.length == 128 * 128;
		for (int pixel : pixels) {
			assert pixel == 0x123456FF : "Center crop or RGBA conversion failed";
		}
		reject(dataUri(new byte[] { 1, 2, 3 }));
		reject(dataUri(png(new BufferedImage(8193, 1, BufferedImage.TYPE_INT_RGB))));
		reject(dataUri(new byte[2 * 1024 * 1024 + 1]));
		checkHttp(png);
		checkToast(inline);
		assert "United States".equals(PixelFlagRenderer.getFullCountryName("US", ""));
		assert "International".equals(PixelFlagRenderer.getFullCountryName("?", ""));
		System.out.println("Cover art and toast checks passed");
	}

	private static void checkHttp(byte[] png) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/ok", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(200, png.length);
				exchange.getResponseBody().write(png);
			}
		});
		server.createContext("/large", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(200, 0);
				exchange.getResponseBody().write(new byte[2 * 1024 * 1024 + 1]);
			}
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			assert CoverArtCache.decode(base + "/ok")[0] == 0x123456FF;
			reject(base + "/missing");
			reject(base + "/large");
		} finally {
			server.stop(0);
		}
	}

	private static void checkToast(String inline) {
		var toast = new RadioToastOverlay.Toast("Spotify", "Title", "Artist", 0xFFFFFFFF, "", true);
		assert toast.elapsedMs(1_000_000_000L, true) == -1;
		assert toast.elapsedMs(8_000_000_000L, false) == 0 : "Expired behind the wheel";
		toast.updateArtwork("Spotify", "Old", "Artist", inline);
		assert toast.artwork.isEmpty();
		toast.updateArtwork("Album", "Title", "Artist", inline);
		assert toast.station.equals("Album");
		assert toast.artwork.equals(inline);
		assert toast.elapsedMs(8_750_000_000L, false) == 750 : "Late art restarted the timer";
		var radio = new RadioToastOverlay.Toast("Radio", "Title", "Artist", 0xFFFFFFFF, "", false);
		radio.updateArtwork("Album", "Title", "Artist", inline);
		assert radio.artwork.isEmpty() && radio.station.equals("Radio");
	}

	private static byte[] png(BufferedImage image) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		ImageIO.write(image, "png", bytes);
		return bytes.toByteArray();
	}

	private static String dataUri(byte[] bytes) {
		return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes);
	}

	private static void reject(String url) throws Exception {
		try {
			CoverArtCache.decode(url);
			throw new AssertionError("Expected invalid cover to be rejected");
		} catch (IOException expected) {
			// Invalid source, oversized payload or non-200 response.
		}
	}
}
