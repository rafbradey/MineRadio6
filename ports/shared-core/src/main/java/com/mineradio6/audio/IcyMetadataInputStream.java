package com.mineradio6.audio;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strips inline Icecast/Shoutcast ICY metadata frames from a live MP3 stream
 * and notifies listeners with live (artist, title) updates.
 */
public final class IcyMetadataInputStream extends InputStream {
	private static final Pattern TITLE = Pattern.compile(
			"(?:^|;)\\s*StreamTitle\\s*=\\s*(['\"])(.*?)\\1\\s*(?=;|$)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
	private final InputStream in;
	private final int metaInterval;
	private final BiConsumer<String, String> onTrackUpdate;
	private final byte[] metadata = new byte[255 * 16];
	private byte[] previous = new byte[0];
	private int bytesUntilMeta;
	private String lastRawTitle = "";

	public IcyMetadataInputStream(InputStream in, int metaInterval, BiConsumer<String, String> onTrackUpdate) {
		this.in = in;
		this.metaInterval = metaInterval;
		this.bytesUntilMeta = metaInterval;
		this.onTrackUpdate = onTrackUpdate;
	}

	@Override
	public int read() throws IOException {
		if (this.metaInterval <= 0) {
			return this.in.read();
		}
		if (this.bytesUntilMeta == 0) {
			readMetadataBlock();
		}
		int b = this.in.read();
		if (b != -1) {
			this.bytesUntilMeta--;
		}
		return b;
	}

	@Override
	public int read(byte[] b, int off, int len) throws IOException {
		Objects.checkFromIndexSize(off, len, b.length);
		if (len == 0) {
			return 0;
		}
		if (this.metaInterval <= 0) {
			return this.in.read(b, off, len);
		}
		if (this.bytesUntilMeta == 0) {
			readMetadataBlock();
		}
		int read = this.in.read(b, off, Math.min(len, this.bytesUntilMeta));
		if (read > 0) {
			this.bytesUntilMeta -= read;
		}
		return read;
	}

	@Override
	public int available() throws IOException {
		return this.metaInterval > 0 ? Math.min(this.bytesUntilMeta, this.in.available()) : this.in.available();
	}

	@Override
	public void close() throws IOException {
		this.in.close();
	}

	private void readMetadataBlock() throws IOException {
		this.bytesUntilMeta = this.metaInterval;
		int length = this.in.read() * 16;
		if (length <= 0) {
			return;
		}
		for (int offset = 0; offset < length;) {
			int read = this.in.read(this.metadata, offset, length - offset);
			if (read <= 0) {
				throw new EOFException("Incomplete ICY metadata block");
			}
			offset += read;
		}
		while (length > 0 && this.metadata[length - 1] == 0) {
			length--;
		}
		// Some stations repeat the same padded block at every interval.
		if (Arrays.equals(this.previous, 0, this.previous.length, this.metadata, 0, length)) {
			return;
		}
		this.previous = Arrays.copyOf(this.metadata, length);
		String meta = new String(this.previous, StandardCharsets.UTF_8);
		if (meta.indexOf('\uFFFD') >= 0) {
			meta = new String(this.previous, StandardCharsets.ISO_8859_1);
		}
		Matcher matcher = TITLE.matcher(meta);
		if (!matcher.find()) {
			return;
		}
		String rawTitle = matcher.group(2).trim().replace("\\'", "'").replace("\\\"", "\"");
		if (!rawTitle.isBlank() && !rawTitle.equals(this.lastRawTitle)) {
			this.lastRawTitle = rawTitle;
			String[] split = splitArtistAndTitle(rawTitle);
			this.onTrackUpdate.accept(split[0], split[1]);
		}
	}

	public static String[] splitArtistAndTitle(String raw) {
		int sep = raw.indexOf(" - ");
		if (sep > 0 && sep + 3 < raw.length()) {
			String artist = raw.substring(0, sep).trim();
			String title = raw.substring(sep + 3).trim();
			return new String[] { artist, title };
		}
		return new String[] { "LIVE BROADCAST", raw.trim() };
	}
}
