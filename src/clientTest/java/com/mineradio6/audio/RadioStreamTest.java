package com.mineradio6.audio;

import com.mineradio6.config.RadioStation;
import com.mineradio6.provider.RadioBrowserTest;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.sound.sampled.SourceDataLine;

/** Exercises JLayer against a loopback fixture. No audio device or internet connection required. */
public final class RadioStreamTest {
	public static void main(String[] args) throws Exception {
		testIcy();
		testVolume();
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			server.setExecutor(executor);
			server.start();
			try {
				testPlayer(server, base);
				RadioBrowserTest.run(server, base);
			} finally {
				server.stop(0);
			}
		}
		System.out.println("Radio stream, ICY, volume and discovery checks passed.");
	}

	private static void testIcy() throws IOException {
		ByteArrayOutputStream data = new ByteArrayOutputStream();
		byte[] utf = "StreamTitle='A - It's ✓';StreamUrl='';".getBytes(StandardCharsets.UTF_8);
		byte[] latin = "streamtitle = \"B - Café\";".getBytes(StandardCharsets.ISO_8859_1);
		for (byte[] tag : List.of(utf, new byte[0], utf, latin)) {
			data.write(new byte[] { 1, 2, 3 });
			metadata(data, tag);
		}
		List<String> updates = new ArrayList<>();
		var fragmented = new ByteArrayInputStream(data.toByteArray()) {
			@Override
			public int read(byte[] b, int off, int len) {
				return super.read(b, off, Math.min(len, 2));
			}
		};
		try (var icy = new IcyMetadataInputStream(fragmented, 3, (artist, title) -> updates.add(artist + "/" + title))) {
			check(icy.read() == 1 && icy.skip(3) == 3 && icy.read() == 2, "ICY single-byte and skip boundary");
			check(Arrays.equals(icy.readAllBytes(), new byte[] { 3, 1, 2, 3, 1, 2, 3 }), "ICY framing");
			check(updates.equals(List.of("A/It's ✓", "B/Café")), "ICY title handling " + updates);
		}
		byte[] truncated = { 3, 1, 'x' };
		try (var icy = new IcyMetadataInputStream(new ByteArrayInputStream(truncated), 1, (a, t) -> {})) {
			icy.readAllBytes();
			throw new AssertionError("Incomplete metadata accepted");
		} catch (EOFException expected) {
			// Partial titles must never be published.
		}
	}

	private static void metadata(ByteArrayOutputStream data, byte[] tag) throws IOException {
		int blocks = (tag.length + 15) / 16;
		data.write(blocks);
		data.write(Arrays.copyOf(tag, blocks * 16));
	}

	private static void testVolume() {
		RadioAudioEngine engine = new RadioAudioEngine();
		short[] source = { Short.MIN_VALUE, 0, Short.MAX_VALUE };
		byte[] bytes = new byte[6];
		engine.setVolume(1.5F);
		engine.scalePcm(source, 3, bytes);
		check(Arrays.equals(bytes, new byte[] { 0, -128, 0, 0, -1, 127 }), "PCM clipping or wrong byte order");
		for (float muted : new float[] { -1F, 0F, Float.NaN }) {
			engine.setVolume(muted);
			engine.scalePcm(source, 3, bytes);
			check(Arrays.equals(bytes, new byte[6]), "Mute");
		}
	}

	private static void testPlayer(HttpServer server, String base) throws Exception {
		AtomicInteger attempts = new AtomicInteger();
		AtomicInteger writes = new AtomicInteger();
		AtomicInteger closes = new AtomicInteger();
		AtomicInteger notifications = new AtomicInteger();
		CountDownLatch release = new CountDownLatch(1);
		RadioAudioEngine engine = new RadioAudioEngine(format -> (SourceDataLine) Proxy.newProxyInstance(
				RadioStreamTest.class.getClassLoader(), new Class<?>[] { SourceDataLine.class }, (line, method, args) -> {
					if (method.getName().equals("write")) {
						writes.incrementAndGet();
						return args[2];
					}
					if (method.getName().equals("close")) {
						closes.incrementAndGet();
					}
					return null;
				}));
		engine.setListener((s, t, a, c, u) -> notifications.incrementAndGet());
		server.createContext("/redirect", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().add("Location", "./live");
				exchange.sendResponseHeaders(302, -1);
			}
		});
		server.createContext("/live", exchange -> {
			try (exchange) {
				int n = attempts.incrementAndGet();
				exchange.getResponseHeaders().add("icy-metaint", "417");
				exchange.sendResponseHeaders(200, 0);
				// Silent MPEG-1 Layer III frames at 128 kbps, 44.1 kHz.
				byte[] frame = new byte[417];
				frame[0] = (byte) 0xff;
				frame[1] = (byte) 0xfb;
				frame[2] = (byte) 0x90;
				ByteArrayOutputStream body = new ByteArrayOutputStream();
				for (int i = 0; i < 8; i++) {
					body.write(frame);
					metadata(body, "StreamTitle='Station - Test';".getBytes(StandardCharsets.UTF_8));
				}
				exchange.getResponseBody().write(body.toByteArray());
				exchange.getResponseBody().flush();
				if (n == 2) {
					release.await(10, TimeUnit.SECONDS);
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		RadioStation station = new RadioStation("id", "Station", "Genre", "", "", base + "/redirect", 0, 0, 0);
		try {
			engine.playLiveStation(station);
			// Wait until JLayer has consumed the second response and is reading ahead.
			await(() -> attempts.get() == 2 && notifications.get() == 2 && writes.get() >= 14, "Reconnect after silent EOF");
			check(engine.getCurrentTitle().equals("Test"), "Decoded ICY track");
			engine.setExternalNowPlaying("SPOTIFY", "Other", "Artist", "SPOTIFY", 0, "", false);
			await(() -> closes.get() == 2, "Cancellation while blocked on a socket");
			check(!engine.isLiveRadioStreaming() && engine.getCurrentTitle().equals("Other")
					&& notifications.get() == 2, "Stale radio updates or duplicate toasts");
			engine.playLiveStation(station);
			await(() -> engine.getStatus() == RadioAudioEngine.PlaybackStatus.ERROR, "Repeated EOF must end in ERROR");
			check(attempts.get() == 4 && closes.get() == 4 && !engine.getCurrentError().isBlank(), "Bounded retry and cleanup");
		} finally {
			engine.stop();
			release.countDown();
		}
	}

	private static void await(BooleanSupplier ready, String message) throws InterruptedException {
		long start = System.nanoTime();
		while (!ready.getAsBoolean() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
			Thread.sleep(10);
		}
		check(ready.getAsBoolean(), message);
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
