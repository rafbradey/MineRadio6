package com.mineradio6.provider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mineradio6.MineRadio6Client;
import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Cross-platform local OS media session bridge targeting Spotify Desktop (Java 8 / MC 1.8.9).
 * Provides desktop Spotify metadata and controls without requiring an API Client ID.
 */
public final class LocalMediaProvider {
	public static final class LocalMediaState {
		public static final LocalMediaState EMPTY = new LocalMediaState(false, false, "", "", "", "", -1);

		private final boolean detected;
		private final boolean playing;
		private final String title;
		private final String artist;
		private final String album;
		private final String artUrl;
		private final int volumePercent;

		public LocalMediaState(
				boolean detected,
				boolean playing,
				String title,
				String artist,
				String album,
				String artUrl,
				int volumePercent
		) {
			this.detected = detected;
			this.playing = playing;
			this.title = title != null ? title : "";
			this.artist = artist != null ? artist : "";
			this.album = album != null ? album : "";
			this.artUrl = artUrl != null ? artUrl : "";
			this.volumePercent = volumePercent;
		}

		public boolean detected() { return this.detected; }
		public boolean playing() { return this.playing; }
		public String title() { return this.title; }
		public String artist() { return this.artist; }
		public String album() { return this.album; }
		public String artUrl() { return this.artUrl; }
		public int volumePercent() { return this.volumePercent; }
	}

	private enum OsType {
		WINDOWS,
		MAC,
		LINUX,
		OTHER
	}

	private static final OsType OS = detectOs();

	private volatile Thread executorThread;
	private final ExecutorService executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
		@Override
		public Thread newThread(final Runnable r) {
			Thread t = new Thread(() -> {
				executorThread = Thread.currentThread();
				r.run();
			}, "MineRadio6-LocalMedia");
			t.setDaemon(true);
			return t;
		}
	});
	private final java.util.concurrent.ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
		@Override
		public Thread newThread(Runnable r) {
			Thread t = new Thread(r, "MineRadio6-LocalMedia-Watchdog");
			t.setDaemon(true);
			return t;
		}
	});

	private volatile LocalMediaState lastState = LocalMediaState.EMPTY;
	private volatile boolean shutdownRequested = false;
	private final Object pollLock = new Object();
	private CompletableFuture<LocalMediaState> inFlightPoll;

	private Process winProcess;
	private BufferedWriter winIn;
	private BufferedReader winOut;
	private long lastWinStartAttemptMs = 0L;
	private String cachedThumbKey = "";
	private String cachedArtDataUrl = "";

	public LocalMediaProvider() {
		Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
			@Override
			public void run() {
				shutdownSync();
			}
		}, "MineRadio6-LocalMedia-Shutdown"));
	}

	public LocalMediaState getLastState() {
		return this.lastState;
	}

	public boolean isDetected() {
		return this.lastState.detected();
	}

	public CompletableFuture<LocalMediaState> pollAsync() {
		if (this.shutdownRequested || OS == OsType.OTHER) {
			return CompletableFuture.completedFuture(LocalMediaState.EMPTY);
		}
		if (Thread.currentThread() == this.executorThread) {
			return CompletableFuture.completedFuture(pollSync());
		}
		synchronized (this.pollLock) {
			if (this.inFlightPoll != null && !this.inFlightPoll.isDone()) {
				return this.inFlightPoll;
			}
			CompletableFuture<LocalMediaState> f = CompletableFuture.supplyAsync(this::pollSync, this.executor);
			this.inFlightPoll = f;
			return f;
		}
	}

	public CompletableFuture<LocalMediaState> resetAndPollAsync() {
		if (this.shutdownRequested || OS == OsType.OTHER) {
			return CompletableFuture.completedFuture(LocalMediaState.EMPTY);
		}
		Process existing = this.winProcess;
		if (existing != null && existing.isAlive()) {
			try {
				existing.destroyForcibly();
			} catch (Exception ignored) {
			}
		}
		synchronized (this.pollLock) {
			this.inFlightPoll = null;
		}
		return CompletableFuture.supplyAsync(() -> {
			destroyWindowsDaemon();
			this.lastWinStartAttemptMs = 0L;
			this.cachedThumbKey = "";
			this.cachedArtDataUrl = "";
			this.lastState = LocalMediaState.EMPTY;
			return pollSync();
		}, this.executor);
	}

	public CompletableFuture<Boolean> playAsync() { return sendControlAsync("PLAY"); }
	public CompletableFuture<Boolean> pauseAsync() { return sendControlAsync("PAUSE"); }
	public CompletableFuture<Boolean> togglePlayPauseAsync() { return sendControlAsync("TOGGLE"); }
	public CompletableFuture<Boolean> nextAsync() { return sendControlAsync("NEXT"); }
	public CompletableFuture<Boolean> previousAsync() { return sendControlAsync("PREV"); }

	public CompletableFuture<Boolean> setVolumePercentAsync(int pct) {
		int clamped = Math.max(0, Math.min(100, pct));
		return sendControlAsync("VOL " + clamped);
	}

	public boolean openSpotifyUri(String spotifyUri) {
		if (spotifyUri == null || !spotifyUri.startsWith("spotify:")) {
			return false;
		}
		try {
			if (OS == OsType.WINDOWS) {
				new ProcessBuilder("cmd.exe", "/c", "start", "", spotifyUri).start();
				return true;
			}
			if (OS == OsType.MAC) {
				new ProcessBuilder("open", spotifyUri).start();
				return true;
			}
			if (OS == OsType.LINUX) {
				new ProcessBuilder("xdg-open", spotifyUri).start();
				return true;
			}
			if (Desktop.isDesktopSupported()) {
				Desktop.getDesktop().browse(URI.create(spotifyUri));
				return true;
			}
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Failed to open Spotify URI {}: {}", spotifyUri, e.getMessage());
		}
		return false;
	}

	public void shutdown() {
		this.shutdownRequested = true;
		this.watchdog.shutdownNow();
		this.executor.execute(this::shutdownSync);
		this.executor.shutdown();
	}

	private CompletableFuture<Boolean> sendControlAsync(final String command) {
		if (this.shutdownRequested || OS == OsType.OTHER) {
			return CompletableFuture.completedFuture(Boolean.FALSE);
		}
		if (Thread.currentThread() == this.executorThread) {
			return CompletableFuture.completedFuture(sendControlSync(command));
		}
		return CompletableFuture.supplyAsync(() -> sendControlSync(command), this.executor);
	}

	private LocalMediaState pollSync() {
		try {
			LocalMediaState state;
			switch (OS) {
				case WINDOWS:
					state = pollWindows();
					break;
				case MAC:
					state = pollMac();
					break;
				case LINUX:
					state = pollLinux();
					break;
				default:
					state = LocalMediaState.EMPTY;
					break;
			}
			this.lastState = state != null ? state : LocalMediaState.EMPTY;
			return this.lastState;
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Local media poll error: {}", e.getMessage());
			return this.lastState;
		}
	}

	private boolean sendControlSync(String command) {
		try {
			switch (OS) {
				case WINDOWS:
					return sendWindowsControl(command);
				case MAC:
					return sendMacControl(command);
				case LINUX:
					return sendLinuxControl(command);
				default:
					return false;
			}
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Local media command {} failed: {}", command, e.getMessage());
			return false;
		}
	}

	// ==================== WINDOWS (SMTC + Core Audio) ====================

	private boolean ensureWindowsDaemon() {
		if (this.winProcess != null && this.winProcess.isAlive() && this.winIn != null && this.winOut != null) {
			return true;
		}
		long now = System.currentTimeMillis();
		if (now - this.lastWinStartAttemptMs < 5000L) {
			return false;
		}
		this.lastWinStartAttemptMs = now;
		destroyWindowsDaemon();

		try {
			String encodedScript = Base64.getEncoder().encodeToString(
					WINDOWS_DAEMON_SCRIPT.getBytes(StandardCharsets.UTF_16LE)
			);
			ProcessBuilder pb = new ProcessBuilder(
					"powershell.exe",
					"-NoProfile",
					"-NonInteractive",
					"-WindowStyle", "Hidden",
					"-ExecutionPolicy", "Bypass",
					"-EncodedCommand", encodedScript
			);
			pb.redirectErrorStream(false);
			pb.redirectError(new File("NUL"));
			Process p = pb.start();
			BufferedWriter in = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
			BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));

			final Process procRef = p;
			java.util.concurrent.ScheduledFuture<?> startWatch = this.watchdog.schedule(() -> {
				if (procRef.isAlive()) {
					procRef.destroyForcibly();
				}
			}, 12, TimeUnit.SECONDS);
			String line;
			boolean ready = false;
			try {
				long deadline = System.currentTimeMillis() + 12000L;
				while (System.currentTimeMillis() < deadline && (line = out.readLine()) != null) {
					if ("READY".equals(line.trim())) {
						ready = true;
						break;
					}
				}
			} finally {
				startWatch.cancel(false);
			}

			if (!ready || !p.isAlive()) {
				p.destroyForcibly();
				return false;
			}

			this.winProcess = p;
			this.winIn = in;
			this.winOut = out;
			return true;
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Failed to start Windows SMTC daemon: {}", e.getMessage());
			destroyWindowsDaemon();
			return false;
		}
	}

	private String sendWindowsLine(final String cmd) {
		if (!ensureWindowsDaemon()) {
			return null;
		}
		final Process procRef = this.winProcess;
		java.util.concurrent.ScheduledFuture<?> readWatch = this.watchdog.schedule(() -> {
			if (procRef != null && procRef.isAlive()) {
				procRef.destroyForcibly();
			}
		}, 5, TimeUnit.SECONDS);
		try {
			this.winIn.write(cmd);
			this.winIn.newLine();
			this.winIn.flush();
			String resp = this.winOut.readLine();
			if (resp == null) {
				destroyWindowsDaemon();
				return null;
			}
			return resp;
		} catch (Exception e) {
			destroyWindowsDaemon();
			return null;
		} finally {
			readWatch.cancel(false);
		}
	}

	private LocalMediaState pollWindows() {
		String line = sendWindowsLine("POLL");
		if (isBlank(line)) {
			return LocalMediaState.EMPTY;
		}
		try {
			JsonObject obj = new JsonParser().parse(line).getAsJsonObject();
			boolean detected = getBool(obj, "detected");
			if (!detected) {
				return LocalMediaState.EMPTY;
			}
			boolean playing = getBool(obj, "playing");
			String title = getStr(obj, "title");
			String artist = getStr(obj, "artist");
			String album = getStr(obj, "album");
			int vol = obj.has("vol") && !obj.get("vol").isJsonNull() ? obj.get("vol").getAsInt() : -1;
			String thumbKey = getStr(obj, "thumbKey");
			String thumb = getStr(obj, "thumb");

			String artUrl = "";
			if (!isBlank(thumb)) {
				artUrl = "data:image/png;base64," + thumb;
				this.cachedThumbKey = thumbKey;
				this.cachedArtDataUrl = artUrl;
			} else if (!isBlank(thumbKey) && thumbKey.equals(this.cachedThumbKey)) {
				artUrl = this.cachedArtDataUrl;
			}
			return new LocalMediaState(true, playing, title, artist, album, artUrl, vol);
		} catch (Exception e) {
			return LocalMediaState.EMPTY;
		}
	}

	private boolean sendWindowsControl(String command) {
		String line = sendWindowsLine(command);
		if (isBlank(line)) {
			return false;
		}
		try {
			JsonObject obj = new JsonParser().parse(line).getAsJsonObject();
			return getBool(obj, "ok");
		} catch (Exception e) {
			return false;
		}
	}

	private void destroyWindowsDaemon() {
		Process p = this.winProcess;
		BufferedWriter in = this.winIn;
		this.winProcess = null;
		this.winIn = null;
		this.winOut = null;
		if (in != null) {
			try {
				in.write("QUIT");
				in.newLine();
				in.flush();
				in.close();
			} catch (Exception ignored) {
			}
		}
		if (p != null) {
			try {
				if (!p.waitFor(400, TimeUnit.MILLISECONDS)) {
					p.destroyForcibly();
				}
			} catch (Exception ignored) {
				p.destroyForcibly();
			}
		}
	}

	private void shutdownSync() {
		destroyWindowsDaemon();
	}

	// ==================== MACOS (AppleScript) ====================

	private LocalMediaState pollMac() {
		String script = "if application \"Spotify\" is running then\n"
				+ "tell application \"Spotify\"\n"
				+ "set st to (player state as string)\n"
				+ "set v to sound volume\n"
				+ "try\n"
				+ "set t to name of current track\n"
				+ "set a to artist of current track\n"
				+ "set al to album of current track\n"
				+ "set u to artwork url of current track\n"
				+ "on error\n"
				+ "set t to \"\"\n"
				+ "set a to \"\"\n"
				+ "set al to \"\"\n"
				+ "set u to \"\"\n"
				+ "end try\n"
				+ "return \"1||\" & st & \"||\" & v & \"||\" & t & \"||\" & a & \"||\" & al & \"||\" & u\n"
				+ "end tell\n"
				+ "else\n"
				+ "return \"0\"\n"
				+ "end if";
		String out = runQuickCommand("osascript", "-e", script);
		if (out == null || !out.startsWith("1||")) {
			return LocalMediaState.EMPTY;
		}
		String[] parts = out.split("\\|\\|", -1);
		boolean playing = parts.length > 1 && "playing".equalsIgnoreCase(parts[1].trim());
		int vol = -1;
		if (parts.length > 2) {
			try {
				vol = Integer.parseInt(parts[2].trim());
			} catch (NumberFormatException ignored) {
			}
		}
		String title = parts.length > 3 ? parts[3].trim() : "";
		String artist = parts.length > 4 ? parts[4].trim() : "";
		String album = parts.length > 5 ? parts[5].trim() : "";
		String artUrl = parts.length > 6 ? parts[6].trim() : "";
		return new LocalMediaState(true, playing, title, artist, album, artUrl, vol);
	}

	private boolean sendMacControl(String command) {
		String action;
		if ("PLAY".equals(command)) {
			action = "play";
		} else if ("PAUSE".equals(command)) {
			action = "pause";
		} else if ("TOGGLE".equals(command)) {
			action = "playpause";
		} else if ("NEXT".equals(command)) {
			action = "next track";
		} else if ("PREV".equals(command)) {
			action = "previous track";
		} else if (command.startsWith("VOL ")) {
			int pct = Integer.parseInt(command.substring(4).trim());
			action = "set sound volume to " + Math.max(0, Math.min(100, pct));
		} else {
			return false;
		}
		String script = "if application \"Spotify\" is running then tell application \"Spotify\" to " + action;
		return runQuickCommand("osascript", "-e", script) != null;
	}

	// ==================== LINUX (playerctl / MPRIS2) ====================

	private LocalMediaState pollLinux() {
		String out = runQuickCommand(
				"playerctl", "-p", "spotify", "metadata",
				"--format", "{{status}}||{{title}}||{{artist}}||{{album}}||{{mpris:artUrl}}||{{volume}}"
		);
		if (isBlank(out) || !out.contains("||")) {
			return LocalMediaState.EMPTY;
		}
		String[] parts = out.split("\\|\\|", -1);
		boolean playing = parts.length > 0 && "Playing".equalsIgnoreCase(parts[0].trim());
		String title = parts.length > 1 ? parts[1].trim() : "";
		String artist = parts.length > 2 ? parts[2].trim() : "";
		String album = parts.length > 3 ? parts[3].trim() : "";
		String artUrl = parts.length > 4 ? parts[4].trim() : "";
		int vol = -1;
		if (parts.length > 5 && !parts[5].trim().isEmpty()) {
			try {
				vol = (int) Math.round(Double.parseDouble(parts[5].trim()) * 100.0);
			} catch (NumberFormatException ignored) {
			}
		}
		return new LocalMediaState(true, playing, title, artist, album, artUrl, vol);
	}

	private boolean sendLinuxControl(String command) {
		if ("PLAY".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "play") != null || runDbusMpris("Play");
		}
		if ("PAUSE".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "pause") != null || runDbusMpris("Pause");
		}
		if ("TOGGLE".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "play-pause") != null || runDbusMpris("PlayPause");
		}
		if ("NEXT".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "next") != null || runDbusMpris("Next");
		}
		if ("PREV".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "previous") != null || runDbusMpris("Previous");
		}
		if (command.startsWith("VOL ")) {
			int pct = Math.max(0, Math.min(100, Integer.parseInt(command.substring(4).trim())));
			String frac = String.format(Locale.ROOT, "%.2f", pct / 100.0);
			return runQuickCommand("playerctl", "-p", "spotify", "volume", frac) != null;
		}
		return false;
	}

	private boolean runDbusMpris(String method) {
		return runQuickCommand(
				"dbus-send", "--print-reply",
				"--dest=org.mpris.MediaPlayer2.spotify",
				"/org/mpris/MediaPlayer2",
				"org.mpris.MediaPlayer2.Player." + method
		) != null;
	}

	private static String runQuickCommand(String... args) {
		Process p = null;
		try {
			p = new ProcessBuilder(args).redirectErrorStream(false).start();
			if (!p.waitFor(2500, TimeUnit.MILLISECONDS)) {
				p.destroyForcibly();
				return null;
			}
			if (p.exitValue() != 0) {
				return null;
			}
			try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
				StringBuilder sb = new StringBuilder();
				String line;
				while ((line = br.readLine()) != null) {
					if (sb.length() > 0) {
						sb.append('\n');
					}
					sb.append(line);
				}
				return sb.toString().trim();
			}
		} catch (Exception ignored) {
			return null;
		} finally {
			if (p != null && p.isAlive()) {
				p.destroyForcibly();
			}
		}
	}

	private static boolean isBlank(String s) {
		return s == null || s.trim().isEmpty();
	}

	private static boolean getBool(JsonObject obj, String key) {
		return obj.has(key) && !obj.get(key).isJsonNull() && obj.get(key).getAsBoolean();
	}

	private static String getStr(JsonObject obj, String key) {
		return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
	}

	private static OsType detectOs() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.contains("win")) {
			return OsType.WINDOWS;
		}
		if (os.contains("mac")) {
			return OsType.MAC;
		}
		if (os.contains("nux") || os.contains("nix")) {
			return OsType.LINUX;
		}
		return OsType.OTHER;
	}

	private static final String WINDOWS_DAEMON_SCRIPT = ""
			+ "$ErrorActionPreference = 'SilentlyContinue'\n"
			+ "$ProgressPreference = 'SilentlyContinue'\n"
			+ "[Console]::InputEncoding = New-Object System.Text.UTF8Encoding($false)\n"
			+ "[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)\n"
			+ "Add-Type -AssemblyName System.Runtime.WindowsRuntime\n"
			+ "$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]\n"
			+ "$asStreamMethod = ([System.IO.WindowsRuntimeStreamExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsStream' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IRandomAccessStream' })[0]\n"
			+ "function Await($WinRtTask, $ResultType, $TimeoutMs = 3000) {\n"
			+ "  $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)\n"
			+ "  $netTask = $asTask.Invoke($null, @($WinRtTask))\n"
			+ "  if (-not $netTask.Wait($TimeoutMs)) { return $null }\n"
			+ "  return $netTask.Result\n"
			+ "}\n"
			+ "[Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager,Windows.Media.Control,ContentType=WindowsRuntime] | Out-Null\n"
			+ "[Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties,Windows.Media.Control,ContentType=WindowsRuntime] | Out-Null\n"
			+ "[Windows.Storage.Streams.IRandomAccessStreamWithContentType,Windows.Storage.Streams,ContentType=WindowsRuntime] | Out-Null\n"
			+ "Add-Type -TypeDefinition @'\n"
			+ "using System;\n"
			+ "using System.Diagnostics;\n"
			+ "using System.Runtime.InteropServices;\n"
			+ "public static class MR6SpotifyVol {\n"
			+ "  [ComImport, Guid(\"BCDE0395-E52F-467C-8E3D-C4579291692E\")] private class MMDeviceEnumerator {}\n"
			+ "  [Guid(\"A95664D2-9614-4F35-A746-DE8DB63617E6\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]\n"
			+ "  private interface IMMDeviceEnumerator { int N1(); [PreserveSig] int GetDefaultAudioEndpoint(int df, int role, out IMMDevice d); }\n"
			+ "  [Guid(\"D666063F-1587-4E43-81F1-B948E807363F\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]\n"
			+ "  private interface IMMDevice { [PreserveSig] int Activate(ref Guid iid, int cls, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o); }\n"
			+ "  [Guid(\"77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]\n"
			+ "  private interface IAudioSessionManager2 { int N1(); int N2(); [PreserveSig] int GetSessionEnumerator(out IAudioSessionEnumerator e); }\n"
			+ "  [Guid(\"E2F5BB11-0570-40CA-ACDD-3AA01277DEE8\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]\n"
			+ "  private interface IAudioSessionEnumerator { [PreserveSig] int GetCount(out int c); [PreserveSig] int GetSession(int i, out IAudioSessionControl2 s); }\n"
			+ "  [Guid(\"BFB7FF88-7239-4FC9-8FA2-07C950BE9C6D\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]\n"
			+ "  private interface IAudioSessionControl2 { int N0(); int N1(); int N2(); int N3(); int N4(); int N5(); int N6(); int N7(); int N8(); int N9(); int N10(); [PreserveSig] int GetProcessId(out uint pid); }\n"
			+ "  [Guid(\"87CE5498-68D6-44E5-9215-6DA47EF883D8\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]\n"
			+ "  private interface ISimpleAudioVolume { [PreserveSig] int SetMasterVolume(float lvl, ref Guid ctx); [PreserveSig] int GetMasterVolume(out float lvl); }\n"
			+ "  public static int GetVol() {\n"
			+ "    try {\n"
			+ "      var en = (IMMDeviceEnumerator)(new MMDeviceEnumerator()); IMMDevice dev; en.GetDefaultAudioEndpoint(0, 1, out dev);\n"
			+ "      Guid iid = typeof(IAudioSessionManager2).GUID; object o; dev.Activate(ref iid, 0, IntPtr.Zero, out o);\n"
			+ "      IAudioSessionEnumerator se; ((IAudioSessionManager2)o).GetSessionEnumerator(out se); int n; se.GetCount(out n);\n"
			+ "      for (int i = 0; i < n; i++) {\n"
			+ "        IAudioSessionControl2 c; se.GetSession(i, out c); uint pid; c.GetProcessId(out pid); if (pid == 0) continue;\n"
			+ "        try { using (var p = Process.GetProcessById((int)pid)) { if (p.ProcessName.Equals(\"Spotify\", StringComparison.OrdinalIgnoreCase)) {\n"
			+ "          var v = c as ISimpleAudioVolume; if (v != null) { float l; v.GetMasterVolume(out l); return (int)Math.Round(l * 100f); }\n"
			+ "        }}} catch {}\n"
			+ "      }\n"
			+ "    } catch {}\n"
			+ "    return -1;\n"
			+ "  }\n"
			+ "  public static bool SetVol(int pct) {\n"
			+ "    bool any = false;\n"
			+ "    try {\n"
			+ "      float t = Math.Max(0f, Math.Min(1f, pct / 100f));\n"
			+ "      var en = (IMMDeviceEnumerator)(new MMDeviceEnumerator()); IMMDevice dev; en.GetDefaultAudioEndpoint(0, 1, out dev);\n"
			+ "      Guid iid = typeof(IAudioSessionManager2).GUID; object o; dev.Activate(ref iid, 0, IntPtr.Zero, out o);\n"
			+ "      IAudioSessionEnumerator se; ((IAudioSessionManager2)o).GetSessionEnumerator(out se); int n; se.GetCount(out n);\n"
			+ "      Guid ctx = Guid.Empty;\n"
			+ "      for (int i = 0; i < n; i++) {\n"
			+ "        IAudioSessionControl2 c; se.GetSession(i, out c); uint pid; c.GetProcessId(out pid); if (pid == 0) continue;\n"
			+ "        try { using (var p = Process.GetProcessById((int)pid)) { if (p.ProcessName.Equals(\"Spotify\", StringComparison.OrdinalIgnoreCase)) {\n"
			+ "          var v = c as ISimpleAudioVolume; if (v != null) { v.SetMasterVolume(t, ref ctx); any = true; }\n"
			+ "        }}} catch {}\n"
			+ "      }\n"
			+ "    } catch {}\n"
			+ "    return any;\n"
			+ "  }\n"
			+ "}\n"
			+ "'@\n"
			+ "$script:mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]) 3000\n"
			+ "$lastThumbKey = ''\n"
			+ "function Get-SpotifySession() {\n"
			+ "  try {\n"
			+ "    if ($null -eq $script:mgr) {\n"
			+ "      $script:mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]) 3000\n"
			+ "    }\n"
			+ "    if ($null -eq $script:mgr) { return $null }\n"
			+ "    $sessions = $script:mgr.GetSessions()\n"
			+ "    $spotifySessions = @()\n"
			+ "    foreach ($s in $sessions) {\n"
			+ "      if ($s.SourceAppUserModelId -and ($s.SourceAppUserModelId -imatch 'spotify')) { $spotifySessions += $s }\n"
			+ "    }\n"
			+ "    if ($spotifySessions.Count -eq 0) {\n"
			+ "      $cur = $script:mgr.GetCurrentSession()\n"
			+ "      if ($null -ne $cur -and $cur.SourceAppUserModelId -and ($cur.SourceAppUserModelId -imatch 'spotify')) { return $cur }\n"
			+ "      return $null\n"
			+ "    }\n"
			+ "    if ($spotifySessions.Count -eq 1) { return $spotifySessions[0] }\n"
			+ "    foreach ($s in $spotifySessions) {\n"
			+ "      try { if ($s.GetPlaybackInfo().PlaybackStatus.ToString() -eq 'Playing') { return $s } } catch {}\n"
			+ "    }\n"
			+ "    $cur = $script:mgr.GetCurrentSession()\n"
			+ "    if ($null -ne $cur -and $cur.SourceAppUserModelId -and ($cur.SourceAppUserModelId -imatch 'spotify')) { return $cur }\n"
			+ "    return $spotifySessions[0]\n"
			+ "  } catch {\n"
			+ "    $script:mgr = $null\n"
			+ "    return $null\n"
			+ "  }\n"
			+ "}\n"
			+ "[Console]::Out.WriteLine('READY')\n"
			+ "[Console]::Out.Flush()\n"
			+ "while ($true) {\n"
			+ "  $cmd = [Console]::In.ReadLine()\n"
			+ "  if ($null -eq $cmd) { break }\n"
			+ "  $cmd = $cmd.Trim()\n"
			+ "  if ($cmd -eq 'QUIT') { break }\n"
			+ "  try {\n"
			+ "    $s = Get-SpotifySession\n"
			+ "    if ($cmd -eq 'POLL') {\n"
			+ "      if ($null -eq $s) {\n"
			+ "        [Console]::Out.WriteLine('{\"detected\":false}')\n"
			+ "      } else {\n"
			+ "        $info = $s.GetPlaybackInfo()\n"
			+ "        $playing = ($null -ne $info -and $info.PlaybackStatus.ToString() -eq 'Playing')\n"
			+ "        $props = Await ($s.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties]) 2500\n"
			+ "        $title = if ($null -ne $props -and $props.Title) { $props.Title } else { '' }\n"
			+ "        $artist = if ($null -ne $props -and $props.Artist) { $props.Artist } else { '' }\n"
			+ "        $album = if ($null -ne $props -and $props.AlbumTitle) { $props.AlbumTitle } else { '' }\n"
			+ "        $tkey = $title + '|' + $artist\n"
			+ "        $thumbB64 = $null\n"
			+ "        if (($null -ne $props) -and ($tkey -ne $lastThumbKey) -and ($null -ne $props.Thumbnail)) {\n"
			+ "          try {\n"
			+ "            $rstream = Await ($props.Thumbnail.OpenReadAsync()) ([Windows.Storage.Streams.IRandomAccessStreamWithContentType]) 2000\n"
			+ "            if ($null -ne $rstream) {\n"
			+ "              $ns = $asStreamMethod.Invoke($null, @($rstream))\n"
			+ "              $ms = New-Object System.IO.MemoryStream\n"
			+ "              $ns.CopyTo($ms)\n"
			+ "              $bytes = $ms.ToArray()\n"
			+ "              $ns.Dispose(); $ms.Dispose()\n"
			+ "              if ($bytes.Length -gt 0 -and $bytes.Length -lt 1500000) {\n"
			+ "                $thumbB64 = [Convert]::ToBase64String($bytes)\n"
			+ "                $lastThumbKey = $tkey\n"
			+ "              }\n"
			+ "            }\n"
			+ "          } catch {}\n"
			+ "        }\n"
			+ "        $vol = [MR6SpotifyVol]::GetVol()\n"
			+ "        $payload = @{ detected=$true; playing=$playing; title=$title; artist=$artist; album=$album; vol=$vol; thumbKey=$tkey; thumb=$thumbB64 }\n"
			+ "        [Console]::Out.WriteLine(($payload | ConvertTo-Json -Compress))\n"
			+ "      }\n"
			+ "    } elseif ($cmd -eq 'PLAY') {\n"
			+ "      $ok = ($null -ne $s) -and [bool](Await ($s.TryPlayAsync()) ([bool]) 2500)\n"
			+ "      [Console]::Out.WriteLine((@{ ok=[bool]$ok } | ConvertTo-Json -Compress))\n"
			+ "    } elseif ($cmd -eq 'PAUSE') {\n"
			+ "      $ok = ($null -ne $s) -and [bool](Await ($s.TryPauseAsync()) ([bool]) 2500)\n"
			+ "      [Console]::Out.WriteLine((@{ ok=[bool]$ok } | ConvertTo-Json -Compress))\n"
			+ "    } elseif ($cmd -eq 'TOGGLE') {\n"
			+ "      $ok = $false\n"
			+ "      if ($null -ne $s) {\n"
			+ "        $isPlay = $false\n"
			+ "        try { $isPlay = ($s.GetPlaybackInfo().PlaybackStatus.ToString() -eq 'Playing') } catch {}\n"
			+ "        if ($isPlay) { $ok = [bool](Await ($s.TryPauseAsync()) ([bool]) 2500) } else { $ok = [bool](Await ($s.TryPlayAsync()) ([bool]) 2500) }\n"
			+ "      }\n"
			+ "      [Console]::Out.WriteLine((@{ ok=[bool]$ok } | ConvertTo-Json -Compress))\n"
			+ "    } elseif ($cmd -eq 'NEXT') {\n"
			+ "      $ok = $false\n"
			+ "      if ($null -ne $s) {\n"
			+ "        $wasPlay = $false\n"
			+ "        try { $wasPlay = ($s.GetPlaybackInfo().PlaybackStatus.ToString() -eq 'Playing') } catch {}\n"
			+ "        $ok = [bool](Await ($s.TrySkipNextAsync()) ([bool]) 2500)\n"
			+ "        if ($ok -and (-not $wasPlay)) { Await ($s.TryPlayAsync()) ([bool]) 1500 | Out-Null }\n"
			+ "      }\n"
			+ "      [Console]::Out.WriteLine((@{ ok=[bool]$ok } | ConvertTo-Json -Compress))\n"
			+ "    } elseif ($cmd -eq 'PREV') {\n"
			+ "      $ok = $false\n"
			+ "      if ($null -ne $s) {\n"
			+ "        $wasPlay = $false\n"
			+ "        try { $wasPlay = ($s.GetPlaybackInfo().PlaybackStatus.ToString() -eq 'Playing') } catch {}\n"
			+ "        $ok = [bool](Await ($s.TrySkipPreviousAsync()) ([bool]) 2500)\n"
			+ "        if ($ok -and (-not $wasPlay)) { Await ($s.TryPlayAsync()) ([bool]) 1500 | Out-Null }\n"
			+ "      }\n"
			+ "      [Console]::Out.WriteLine((@{ ok=[bool]$ok } | ConvertTo-Json -Compress))\n"
			+ "    } elseif ($cmd.StartsWith('VOL ')) {\n"
			+ "      $pct = [int]$cmd.Substring(4).Trim()\n"
			+ "      $ok = [MR6SpotifyVol]::SetVol($pct)\n"
			+ "      [Console]::Out.WriteLine((@{ ok=[bool]$ok } | ConvertTo-Json -Compress))\n"
			+ "    } else {\n"
			+ "      [Console]::Out.WriteLine('{\"ok\":false}')\n"
			+ "    }\n"
			+ "  } catch {\n"
			+ "    [Console]::Out.WriteLine('{\"ok\":false,\"detected\":false}')\n"
			+ "  }\n"
			+ "  [Console]::Out.Flush()\n"
			+ "}\n";
}
