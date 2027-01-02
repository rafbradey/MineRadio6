package com.mineradio6.provider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Lightweight Java 8 HTTP helper replacing java.net.http.HttpClient for MC 1.8.9.
 */
public final class HttpUtil {
	public static final class Response {
		public final int statusCode;
		public final String body;

		public Response(int statusCode, String body) {
			this.statusCode = statusCode;
			this.body = body != null ? body : "";
		}
	}

	private HttpUtil() {
	}

	public static Response request(String method, String urlStr, Map<String, String> headers, String body, int timeoutMs) throws IOException {
		HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
		conn.setRequestMethod(method);
		conn.setConnectTimeout(timeoutMs);
		conn.setReadTimeout(timeoutMs);
		conn.setInstanceFollowRedirects(true);
		conn.setRequestProperty("User-Agent", "MineRadio6/1.0 (Minecraft 1.8.9)");
		if (headers != null) {
			for (Map.Entry<String, String> e : headers.entrySet()) {
				conn.setRequestProperty(e.getKey(), e.getValue());
			}
		}
		if ("POST".equals(method) || "PUT".equals(method)) {
			conn.setDoOutput(true);
			byte[] data = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
			conn.setFixedLengthStreamingMode(data.length);
			try (OutputStream os = conn.getOutputStream()) {
				if (data.length > 0) {
					os.write(data);
				}
			}
		}
		int code = conn.getResponseCode();
		InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
		String text = in != null ? readAllString(in) : "";
		conn.disconnect();
		return new Response(code, text);
	}

	public static byte[] getBytes(String urlStr, int timeoutMs, int maxBytes) throws IOException {
		HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
		conn.setRequestMethod("GET");
		conn.setConnectTimeout(timeoutMs);
		conn.setReadTimeout(timeoutMs);
		conn.setInstanceFollowRedirects(true);
		conn.setRequestProperty("User-Agent", "MineRadio6/1.0");
		int code = conn.getResponseCode();
		if (code != 200) {
			conn.disconnect();
			return null;
		}
		try (InputStream in = conn.getInputStream()) {
			ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
			byte[] buf = new byte[4096];
			int total = 0;
			int r;
			while ((r = in.read(buf)) != -1) {
				total += r;
				if (total > maxBytes) {
					return null;
				}
				out.write(buf, 0, r);
			}
			return out.toByteArray();
		} finally {
			conn.disconnect();
		}
	}

	private static String readAllString(InputStream in) throws IOException {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
			byte[] buf = new byte[4096];
			int r;
			while ((r = in.read(buf)) != -1) {
				out.write(buf, 0, r);
			}
			return new String(out.toByteArray(), StandardCharsets.UTF_8);
		} finally {
			try {
				in.close();
			} catch (IOException ignored) {
			}
		}
	}
}
