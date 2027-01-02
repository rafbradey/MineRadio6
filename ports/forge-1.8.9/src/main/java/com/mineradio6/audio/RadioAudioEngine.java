package com.mineradio6.audio;

import com.mineradio6.MineRadio6Client;
import com.mineradio6.config.RadioStation;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

public final class RadioAudioEngine {
	public enum PlaybackStatus {
		OFF,
		CONNECTING,
		PLAYING,
		ERROR
	}

	public interface TrackChangeListener {
		void onNowPlayingChanged(String stationName, String title, String artist, int accentColor, String artworkUrl);
	}

	private static final List<Integer> REDIRECT_CODES = Arrays.asList(301, 302, 303, 307, 308);

	private final AtomicLong generation = new AtomicLong(0L);
	private volatile PlaybackStatus status = PlaybackStatus.OFF;
	private volatile boolean liveStreamActive = false;
	private volatile String currentStationName = "RADIO OFF";
	private volatile String currentTitle = "";
	private volatile String currentArtist = "";
	private volatile String currentSourceTag = "LIVE RADIO";
	private volatile String currentError = "";
	private volatile String currentArtworkUrl = "";
	private volatile int currentAccentColor = 0xFFFFE66D;
	private volatile float volume = 0.65F;

	private volatile SourceDataLine activeLine;
	private volatile Thread activeThread;
	private volatile TrackChangeListener listener;

	public void setListener(TrackChangeListener listener) {
		this.listener = listener;
	}

	public PlaybackStatus getStatus() {
		return this.status;
	}

	public boolean isPlayingOrConnecting() {
		return this.status == PlaybackStatus.PLAYING || this.status == PlaybackStatus.CONNECTING;
	}

	public boolean isLiveRadioStreaming() {
		return this.liveStreamActive && isPlayingOrConnecting();
	}

	public String getCurrentStationName() {
		return this.currentStationName;
	}

	public String getCurrentTitle() {
		return this.currentTitle;
	}

	public String getCurrentArtist() {
		return this.currentArtist;
	}

	public String getCurrentSourceTag() {
		return this.currentSourceTag;
	}

	public String getCurrentError() {
		return this.currentError;
	}

	public int getCurrentAccentColor() {
		return this.currentAccentColor;
	}

	public String getCurrentArtworkUrl() {
		return this.currentArtworkUrl;
	}

	public float getVolume() {
		return this.volume;
	}

	public void setVolume(float volume) {
		this.volume = Math.max(0.0F, Math.min(1.0F, volume));
	}

	public void setExternalNowPlaying(
			String stationName,
			String title,
			String artist,
			String sourceTag,
			int accentColor,
			String artworkUrl
	) {
		this.generation.incrementAndGet();
		cleanupActiveResources();
		String newStation = sanitize(stationName);
		String newTitle = sanitize(title);
		String newArtist = sanitize(artist);
		boolean changed = !newTitle.equals(this.currentTitle)
				|| !newArtist.equals(this.currentArtist)
				|| !newStation.equals(this.currentStationName)
				|| this.status != PlaybackStatus.PLAYING;
		this.currentStationName = newStation;
		this.currentTitle = newTitle;
		this.currentArtist = newArtist;
		this.currentSourceTag = sanitize(sourceTag);
		this.currentAccentColor = accentColor;
		this.currentArtworkUrl = artworkUrl != null ? artworkUrl : "";
		this.currentError = "";
		this.status = PlaybackStatus.PLAYING;
		if (changed) {
			notifyListener();
		}
	}

	public void playLiveStation(RadioStation station, String sourceTag) {
		final long gen = this.generation.incrementAndGet();
		cleanupActiveResources();
		this.liveStreamActive = true;
		this.status = PlaybackStatus.CONNECTING;
		this.currentStationName = sanitize(station.name());
		this.currentTitle = "TUNING IN...";
		this.currentArtist = sanitize(station.genre());
		this.currentSourceTag = sourceTag;
		this.currentAccentColor = station.accentColor();
		this.currentArtworkUrl = station.safeImageUrl();
		this.currentError = "";

		Thread worker = new Thread(() -> runIcecastLoop(gen, station), "MineRadio6-Live-" + gen);
		worker.setDaemon(true);
		this.activeThread = worker;
		worker.start();
	}

	public void stop() {
		this.generation.incrementAndGet();
		cleanupActiveResources();
		this.status = PlaybackStatus.OFF;
		this.currentStationName = "RADIO OFF";
		this.currentTitle = "";
		this.currentArtist = "";
		this.currentArtworkUrl = "";
		this.currentError = "";
	}

	private void cleanupActiveResources() {
		this.liveStreamActive = false;
		SourceDataLine line = this.activeLine;
		this.activeLine = null;
		if (line != null) {
			try {
				line.stop();
				line.flush();
				line.close();
			} catch (Exception ignored) {
			}
		}
		Thread t = this.activeThread;
		if (t != null && t != Thread.currentThread()) {
			t.interrupt();
		}
	}

	private void runIcecastLoop(long gen, RadioStation station) {
		HttpURLConnection conn = null;
		Bitstream bitstream = null;
		SourceDataLine line = null;
		try {
			conn = openStreamConnection(station.streamUrl(), 0);
			if (this.generation.get() != gen) {
				return;
			}
			int statusCode = conn.getResponseCode();
			if (statusCode < 200 || statusCode >= 300) {
				throw new IllegalStateException("HTTP " + statusCode);
			}

			int icyMetaInt = parseIcyMetaInt(conn.getHeaderField("icy-metaint"));
			String icyName = sanitize(conn.getHeaderField("icy-name"));
			InputStream raw = new BufferedInputStream(conn.getInputStream(), 32768);
			InputStream audioIn = icyMetaInt > 0
					? new IcyMetadataInputStream(raw, icyMetaInt, (artist, title) -> {
						if (this.generation.get() == gen) {
							this.currentArtist = sanitize(artist);
							this.currentTitle = sanitize(title);
							notifyListener();
						}
					})
					: raw;

			bitstream = new Bitstream(audioIn);
			Decoder decoder = new Decoder();
			byte[] pcmBuf = new byte[8192];

			this.status = PlaybackStatus.PLAYING;
			this.currentTitle = sanitize(station.genre()).toUpperCase();
			this.currentArtist = !icyName.isEmpty() ? icyName : "LIVE STREAM";
			notifyListener();

			while (this.generation.get() == gen) {
				Header header = bitstream.readFrame();
				if (header == null) {
					break;
				}
				SampleBuffer output = (SampleBuffer) decoder.decodeFrame(header, bitstream);
				if (output != null && output.getBufferLength() > 0) {
					if (line == null) {
						AudioFormat fmt = new AudioFormat(
								output.getSampleFrequency(),
								16,
								output.getChannelCount(),
								true,
								false
						);
						line = openDataLine(fmt);
						this.activeLine = line;
					}
					short[] samples = output.getBuffer();
					int sampleLen = output.getBufferLength();
					int byteLen = sampleLen * 2;
					if (pcmBuf.length < byteLen) {
						pcmBuf = new byte[byteLen];
					}
					float vol = this.volume;
					float gain = vol <= 0.001F ? 0.0F : (float) Math.pow(vol, 1.5);
					for (int i = 0; i < sampleLen; i++) {
						int scaled = Math.round(samples[i] * gain);
						short s = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, scaled));
						pcmBuf[i * 2] = (byte) (s & 0xFF);
						pcmBuf[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
					}
					if (this.generation.get() == gen) {
						line.write(pcmBuf, 0, byteLen);
					}
				}
				bitstream.closeFrame();
			}
		} catch (Exception e) {
			if (this.generation.get() == gen) {
				String cleanErr = sanitize(e.getMessage());
				MineRadio6Client.LOGGER.warn("MineRadio 6 live stream error ({}): {}", station.name(), cleanErr);
				this.status = PlaybackStatus.ERROR;
				this.currentError = cleanErr;
				this.currentTitle = "SIGNAL LOST";
				this.currentArtist = "Station offline - try another station";
			}
		} finally {
			if (bitstream != null) {
				try {
					bitstream.close();
				} catch (Exception ignored) {
				}
			}
			if (line != null) {
				try {
					line.stop();
					line.flush();
					line.close();
				} catch (Exception ignored) {
				}
			}
			if (conn != null) {
				conn.disconnect();
			}
		}
	}

	private static HttpURLConnection openStreamConnection(String urlStr, int depth) throws Exception {
		if (depth > 5) {
			throw new IllegalStateException("Too many redirects");
		}
		HttpURLConnection conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
		conn.setInstanceFollowRedirects(false);
		conn.setConnectTimeout(8000);
		conn.setReadTimeout(12000);
		conn.setRequestProperty("User-Agent", "MineRadio6/1.0");
		conn.setRequestProperty("Icy-MetaData", "1");
		conn.setRequestProperty("Accept", "*/*");
		int code = conn.getResponseCode();
		if (REDIRECT_CODES.contains(code)) {
			String location = conn.getHeaderField("Location");
			conn.disconnect();
			if (location == null || location.trim().isEmpty()) {
				throw new IllegalStateException("Empty redirect");
			}
			return openStreamConnection(location, depth + 1);
		}
		return conn;
	}

	private static int parseIcyMetaInt(String header) {
		if (header == null || header.trim().isEmpty()) {
			return -1;
		}
		try {
			return Integer.parseInt(header.trim());
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	private static SourceDataLine openDataLine(AudioFormat format) throws Exception {
		DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
		SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info);
		line.open(format, 32768);
		line.start();
		return line;
	}

	private static String sanitize(String raw) {
		if (raw == null) {
			return "";
		}
		return raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').replaceAll("\\s+", " ").trim();
	}

	private void notifyListener() {
		TrackChangeListener l = this.listener;
		if (l != null) {
			l.onNowPlayingChanged(
					this.currentStationName,
					this.currentTitle,
					this.currentArtist,
					this.currentAccentColor,
					this.currentArtworkUrl
			);
		}
	}
}
