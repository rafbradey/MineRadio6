package com.mineradio6.audio;

import com.mineradio6.config.RadioStation;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pure-Java non-blocking live MP3 internet radio engine via JLayer + real-time Icecast ICY track metadata.
 */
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

	@FunctionalInterface
	interface LineFactory {
		SourceDataLine create(AudioFormat format) throws LineUnavailableException;
	}

	private static final Logger LOGGER = LoggerFactory.getLogger("MineRadio6");
	private static final Pattern WHITESPACE = Pattern.compile("\\s+");
	private final LineFactory lines;
	private volatile PlaybackStatus status = PlaybackStatus.OFF;
	private volatile String currentStationName = "RADIO OFF";
	private volatile String currentTitle = "";
	private volatile String currentArtist = "";
	private volatile String currentSourceTag = "LIVE RADIO";
	private volatile String currentError = "";
	private volatile String currentArtworkUrl = "";
	private volatile int currentAccentColor = 0xFFFFE66D;
	private volatile float volume;
	private volatile float gain;

	private SourceDataLine activeLine;
	private volatile Thread activeThread;
	private volatile TrackChangeListener listener;

	public RadioAudioEngine() {
		this(AudioSystem::getSourceDataLine);
	}

	RadioAudioEngine(LineFactory lines) {
		this.lines = lines;
		setVolume(0.65F);
	}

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
		return this.activeThread != null && isPlayingOrConnecting();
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
		this.volume = Float.isFinite(volume) ? Math.max(0.0F, Math.min(1.0F, volume)) : 0.0F;
		this.gain = this.volume <= 0.001F ? 0.0F : (float) Math.pow(this.volume, 1.5);
	}

	public void setExternalNowPlaying(String stationName, String title, String artist, String sourceTag, int accentColor) {
		setExternalNowPlaying(stationName, title, artist, sourceTag, accentColor, "");
	}

	public void setExternalNowPlaying(
			String stationName,
			String title,
			String artist,
			String sourceTag,
			int accentColor,
			String artworkUrl
	) {
		setExternalNowPlaying(stationName, title, artist, sourceTag, accentColor, artworkUrl, true);
	}

	public synchronized void setExternalNowPlaying(
			String stationName, String title, String artist, String sourceTag, int accentColor, String artworkUrl,
			boolean notifyListener
	) {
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
		if (changed && notifyListener) {
			notifyListener();
		}
	}

	public void playLiveStation(RadioStation station) {
		playLiveStation(station, "LIVE RADIO");
	}

	public synchronized void playLiveStation(RadioStation station, String sourceTag) {
		cleanupActiveResources();
		this.currentStationName = sanitize(station.name());
		this.currentTitle = "TUNING IN...";
		this.currentArtist = sanitize(station.genre());
		this.currentSourceTag = sourceTag;
		this.currentAccentColor = station.accentColor();
		this.currentArtworkUrl = station.safeImageUrl();
		this.currentError = "";

		// Interrupting a virtual thread also closes its blocked socket read.
		Thread worker = new Thread(() -> runIcecastLoop(station), "MineRadio6-Live");
			worker.setDaemon(true);
			this.activeThread = worker;
		this.status = PlaybackStatus.CONNECTING;
		this.activeThread.start();
	}

	public synchronized void stop() {
		cleanupActiveResources();
		this.status = PlaybackStatus.OFF;
		this.currentStationName = "RADIO OFF";
		this.currentTitle = "";
		this.currentArtist = "";
		this.currentArtworkUrl = "";
		this.currentError = "";
	}

	// Called under the engine lock. The worker owns and closes all I/O resources.
	private void cleanupActiveResources() {
		Thread worker = this.activeThread;
		this.activeThread = null;
		if (worker != null) {
			worker.interrupt();
		}
		if (this.activeLine != null) {
			try {
				this.activeLine.stop(); // Release an in-progress write.
			} catch (RuntimeException e) {
				LOGGER.debug("Radio output already unavailable", e);
			}
			this.activeLine = null;
		}
	}

	private boolean isCurrentWorker() {
		return Thread.currentThread() == this.activeThread;
	}

	private void runIcecastLoop(RadioStation station) {
		try {
			try {
				stream(station);
			} catch (EOFException | BitstreamException lost) {
				// Retry a dropped live stream once. An invalid URL or decoder/device failure
				// should surface immediately, without repeatedly hitting a broken station.
				synchronized (this) {
					if (!isCurrentWorker()) {
						return;
					}
					if (this.status != PlaybackStatus.PLAYING) {
						throw lost;
					}
					this.status = PlaybackStatus.CONNECTING;
					this.currentTitle = "RECONNECTING...";
				}
				Thread.sleep(1000L);
				stream(station);
			}
		} catch (Exception e) {
			synchronized (this) {
				if (!isCurrentWorker()) {
					return;
				}
				String error = sanitize(e.getMessage());
				this.currentError = error.isBlank() ? e.getClass().getSimpleName() : error;
				this.currentTitle = "SIGNAL LOST";
				this.currentArtist = "Try tuning in again or choose another station";
				this.status = PlaybackStatus.ERROR;
				this.activeThread = null;
				LOGGER.warn("MineRadio 6 live stream error ({}): {}", station.name(), this.currentError);
			}
		}
	}

	private void stream(RadioStation station) throws Exception {
		HttpURLConnection conn = openStreamConnection(station.streamUrl());
		try (InputStream raw = conn.getInputStream()) {
			int interval = parseIcyMetaInt(conn.getHeaderField("icy-metaint"));
			String icyName = sanitize(conn.getHeaderField("icy-name"));
			synchronized (this) {
				if (!isCurrentWorker()) {
					return;
				}
				this.currentTitle = sanitize(station.genre()).toUpperCase(Locale.ROOT);
				this.currentArtist = icyName.isBlank() ? "LIVE STREAM" : icyName;
			}

			// JLayer already buffers its source. ICY can deliver the first track while
			// Bitstream reads ahead, before we've even opened the audio device.
			InputStream input = interval > 0 ? new IcyMetadataInputStream(raw, interval, this::onTrack) : raw;
			Bitstream bitstream = new Bitstream(input);
			try {
				decode(bitstream);
			} finally {
				bitstream.close();
			}
		} finally {
			conn.disconnect();
		}
	}

	private synchronized void onTrack(String artist, String title) {
		if (isCurrentWorker()) {
			this.currentArtist = sanitize(artist);
			this.currentTitle = sanitize(title);
			if (this.status == PlaybackStatus.PLAYING) {
				notifyListener();
			}
		}
	}

	private void decode(Bitstream bitstream) throws Exception {
		Decoder decoder = new Decoder();
		byte[] pcm = new byte[SampleBuffer.OBUFFERSIZE * Short.BYTES];
		SourceDataLine line = null;
		try {
			while (isCurrentWorker()) {
				Header header = bitstream.readFrame();
				if (header == null) {
					throw new EOFException("Live stream ended");
				}
				SampleBuffer output = (SampleBuffer) decoder.decodeFrame(header, bitstream);
				bitstream.closeFrame();
				if (output == null || output.getBufferLength() == 0 || !isCurrentWorker()) {
					continue;
				}
				if (line == null) {
					AudioFormat format = new AudioFormat(output.getSampleFrequency(), 16, output.getChannelCount(), true, false);
					line = this.lines.create(format);
					line.open(format, 32768);
					line.start();
					synchronized (this) {
						if (!isCurrentWorker()) {
							return;
						}
						this.activeLine = line;
						this.status = PlaybackStatus.PLAYING;
						notifyListener();
					}
				}
				int len = output.getBufferLength();
				scalePcm(output.getBuffer(), len, pcm);
				if (isCurrentWorker() && line.write(pcm, 0, len * Short.BYTES) != len * Short.BYTES) {
					throw new IOException("Audio output unavailable");
				}
			}
		} finally {
			synchronized (this) {
				if (isCurrentWorker()) {
					this.activeLine = null;
				}
			}
			if (line != null) {
				line.close();
			}
		}
	}

	void scalePcm(short[] samples, int length, byte[] pcm) {
		// Gain is clamped to [0, 1] on volume changes, so these signed samples cannot clip.
		float gain = this.gain;
		for (int i = 0; i < length; i++) {
			int scaled = Math.round(samples[i] * gain);
			pcm[i * 2] = (byte) scaled;
			pcm[i * 2 + 1] = (byte) (scaled >> 8);
		}
	}

	private HttpURLConnection openStreamConnection(String url) throws IOException {
		URI uri = URI.create(url);
		for (int redirects = 0; redirects <= 5; redirects++) {
			if (!isCurrentWorker()) {
				throw new InterruptedIOException("Tuning cancelled");
			}
			if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) {
				throw new IOException("Expected an HTTP or HTTPS stream");
			}
			HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
			conn.setInstanceFollowRedirects(false);
			conn.setConnectTimeout(8000);
			conn.setReadTimeout(12000);
			conn.setRequestProperty("User-Agent", "MineRadio6/1.0");
			conn.setRequestProperty("Icy-MetaData", "1");
			try {
				int code = conn.getResponseCode();
				if (code >= 200 && code < 300) {
					return conn;
				}
				if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) {
					throw new IOException("HTTP " + code);
				}
				String location = conn.getHeaderField("Location");
				if (location == null || location.isBlank()) {
					throw new IOException("Empty redirect");
				}
				uri = uri.resolve(location);
			} catch (IOException | RuntimeException e) {
				conn.disconnect();
				throw e;
			}
			conn.disconnect();
		}
		throw new IOException("Too many redirects");
	}

	private static int parseIcyMetaInt(String header) {
		if (header == null || header.isBlank()) {
			return -1;
		}
		try {
			return Integer.parseInt(header.trim());
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	private static String sanitize(String raw) {
		return raw == null ? "" : WHITESPACE.matcher(raw).replaceAll(" ").trim();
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
