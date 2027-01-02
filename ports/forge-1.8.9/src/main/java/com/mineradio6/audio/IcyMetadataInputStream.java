package com.mineradio6.audio;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

public final class IcyMetadataInputStream extends FilterInputStream {
	private final int metaInterval;
	private final BiConsumer<String, String> onTrackUpdate;
	private int bytesUntilMeta;
	private String lastRawTitle = "";

	public IcyMetadataInputStream(InputStream in, int metaInterval, BiConsumer<String, String> onTrackUpdate) {
		super(in);
		this.metaInterval = metaInterval;
		this.bytesUntilMeta = metaInterval;
		this.onTrackUpdate = onTrackUpdate;
	}

	@Override
	public int read() throws IOException {
		if (this.metaInterval <= 0) {
			return super.read();
		}
		if (this.bytesUntilMeta == 0) {
			readMetadataBlock();
			this.bytesUntilMeta = this.metaInterval;
		}
		int b = super.read();
		if (b != -1) {
			this.bytesUntilMeta--;
		}
		return b;
	}

	@Override
	public int read(byte[] b, int off, int len) throws IOException {
		if (this.metaInterval <= 0) {
			return super.read(b, off, len);
		}
		if (len <= 0) {
			return 0;
		}
		if (this.bytesUntilMeta == 0) {
			readMetadataBlock();
			this.bytesUntilMeta = this.metaInterval;
		}
		int toRead = Math.min(len, this.bytesUntilMeta);
		int read = super.read(b, off, toRead);
		if (read > 0) {
			this.bytesUntilMeta -= read;
		}
		return read;
	}

	private void readMetadataBlock() throws IOException {
		int lenByte = super.read();
		if (lenByte <= 0) {
			return;
		}
		int metaLen = lenByte * 16;
		byte[] metaBytes = new byte[metaLen];
		int offset = 0;
		while (offset < metaLen) {
			int r = super.read(metaBytes, offset, metaLen - offset);
			if (r == -1) {
				break;
			}
			offset += r;
		}
		String meta = new String(metaBytes, 0, offset, StandardCharsets.UTF_8).replace("\0", "").trim();
		if (meta.isEmpty()) {
			return;
		}
		String rawTitle = extractStreamTitle(meta);
		if (rawTitle != null && !rawTitle.trim().isEmpty() && !rawTitle.equals(this.lastRawTitle)) {
			this.lastRawTitle = rawTitle;
			String[] split = splitArtistAndTitle(rawTitle);
			this.onTrackUpdate.accept(split[0], split[1]);
		}
	}

	private static String extractStreamTitle(String meta) {
		int idx = meta.indexOf("StreamTitle='");
		if (idx < 0) {
			return null;
		}
		int start = idx + "StreamTitle='".length();
		int end = meta.indexOf("';", start);
		if (end < 0) {
			end = meta.lastIndexOf('\'');
		}
		if (end <= start) {
			return null;
		}
		return meta.substring(start, end).trim();
	}

	public static String[] splitArtistAndTitle(String raw) {
		int sep = raw.indexOf(" - ");
		if (sep > 0 && sep + 3 < raw.length()) {
			return new String[] { raw.substring(0, sep).trim(), raw.substring(sep + 3).trim() };
		}
		return new String[] { "LIVE BROADCAST", raw.trim() };
	}
}
