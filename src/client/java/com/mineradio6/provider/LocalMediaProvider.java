package com.mineradio6.provider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mineradio6.MineRadio6Client;
import java.awt.Desktop;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Cross-platform local OS media session bridge targeting Spotify Desktop.
 * Provides desktop Now Playing, artwork, transport controls, and per-app volume
 * without requiring an API Client ID.
 *
 * - Windows 10/11: Persistent hidden PowerShell bridge using WinRT SMTC + Core Audio ISimpleAudioVolume.
 * - Linux: playerctl / D-Bus MPRIS2 (org.mpris.MediaPlayer2.spotify).
 * - macOS: osascript targeting Spotify (only when already running).
 */
public final class LocalMediaProvider {
	public record LocalMediaState(
			boolean detected,
			boolean playing,
			String title,
			String artist,
			String album,
			String artUrl,
			int volumePercent
	) {
		public static final LocalMediaState EMPTY = new LocalMediaState(false, false, "", "", "", "", -1);
	}

	private enum OsType {
		WINDOWS,
		MAC,
		LINUX,
		OTHER
	}

	private static final OsType OS = detectOs();

	private volatile Thread executorThread;
	private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(() -> {
			this.executorThread = Thread.currentThread();
			r.run();
		}, "MineRadio6-LocalMedia");
		t.setDaemon(true);
		return t;
	});
	private final java.util.concurrent.ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "MineRadio6-LocalMedia-Watchdog");
		t.setDaemon(true);
		return t;
	});

	private volatile LocalMediaState lastState = LocalMediaState.EMPTY;
	private volatile boolean shutdownRequested = false;
	private final Object pollLock = new Object();
	private CompletableFuture<LocalMediaState> inFlightPoll;

	private final Thread shutdownHook = new Thread(this::shutdown, "MineRadio6-LocalMedia-Shutdown");
	private volatile long generation;

	// The worker owns the pipes. Reset and shutdown can interrupt even a pending READY read.
	private volatile Process winProcess;
	private BufferedWriter winIn;
	private BufferedReader winOut;
	private long lastWinStartAttemptMs;
	private long nextProcessCheckMs;
	private volatile long lastWindowsCommandNanos;
	private java.util.concurrent.ScheduledFuture<?> idleWatch;

	public LocalMediaProvider() {
		Runtime.getRuntime().addShutdownHook(this.shutdownHook);
	}

	public LocalMediaState getLastState() {
		return this.lastState;
	}

	public boolean isDetected() {
		return this.lastState.detected();
	}

	public CompletableFuture<LocalMediaState> pollAsync() {
		return requestPoll(false);
	}

	/** Cancel the old bridge and make concurrent polls share the fresh detection result. */
	public CompletableFuture<LocalMediaState> resetAndPollAsync() {
		return requestPoll(true);
	}

	private CompletableFuture<LocalMediaState> requestPoll(boolean reset) {
		final long token;
		synchronized (this.pollLock) {
			if (this.shutdownRequested || OS == OsType.OTHER) {
				return CompletableFuture.completedFuture(LocalMediaState.EMPTY);
			}
			if (reset) {
				this.generation++;
				this.inFlightPoll = null;
				this.lastState = LocalMediaState.EMPTY;
				abortWindowsDaemon();
			}
			token = this.generation;
			if (Thread.currentThread() != this.executorThread) {
				if (this.inFlightPoll == null || this.inFlightPoll.isDone()) {
					this.inFlightPoll = CompletableFuture.supplyAsync(() -> pollSync(token, reset), this.executor);
				}
				return this.inFlightPoll;
			}
		}
		// A synchronous completion handler can call pollAsync().join() on our sole worker.
		return CompletableFuture.completedFuture(pollSync(token, reset));
	}

	public CompletableFuture<Boolean> playAsync() {
		return sendControlAsync("PLAY");
	}

	public CompletableFuture<Boolean> pauseAsync() {
		return sendControlAsync("PAUSE");
	}

	public CompletableFuture<Boolean> togglePlayPauseAsync() {
		return sendControlAsync("TOGGLE");
	}

	public CompletableFuture<Boolean> nextAsync() {
		return sendControlAsync("NEXT");
	}

	public CompletableFuture<Boolean> previousAsync() {
		return sendControlAsync("PREV");
	}

	public CompletableFuture<Boolean> setVolumePercentAsync(int pct) {
		int clamped = Math.max(0, Math.min(100, pct));
		return sendControlAsync("VOL " + clamped);
	}

	/** Accept only item URIs returned by Spotify's playlist and track endpoints. */
	static boolean isSpotifyItemUri(String uri) {
		return uri != null && uri.matches("spotify:(playlist|track|episode|album):[A-Za-z0-9]{22}");
	}

	public boolean openSpotifyUri(String spotifyUri) {
		if (!isSpotifyItemUri(spotifyUri)) {
			return false;
		}
		try {
			if (OS == OsType.MAC) {
				new ProcessBuilder("open", spotifyUri).start();
			} else if (OS == OsType.LINUX) {
				new ProcessBuilder("xdg-open", spotifyUri).start();
			} else if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
				Desktop.getDesktop().browse(URI.create(spotifyUri));
			} else if (OS == OsType.WINDOWS) {
				// Minecraft can run with headless AWT. Pass the URI directly, without cmd.exe.
				new ProcessBuilder("explorer.exe", spotifyUri).start();
			} else {
				return false;
			}
			return true;
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Failed to open Spotify item: {}", e.getMessage());
			return false;
		}
	}

	public void shutdown() {
		synchronized (this.pollLock) {
			if (this.shutdownRequested) {
				return;
			}
			this.shutdownRequested = true;
			this.generation++;
			this.lastState = LocalMediaState.EMPTY;
			this.inFlightPoll = null;
			abortWindowsDaemon();
			// Leave the watchdog active until the worker has exited any pending read.
			this.executor.execute(() -> {
				destroyWindowsDaemon();
				this.watchdog.shutdownNow();
			});
			this.executor.shutdown();
		}
		try {
			Runtime.getRuntime().removeShutdownHook(this.shutdownHook);
		} catch (IllegalStateException ignored) {
			// JVM shutdown is already in progress.
		}
	}

	private CompletableFuture<Boolean> sendControlAsync(String command) {
		final long token;
		synchronized (this.pollLock) {
			if (this.shutdownRequested || OS == OsType.OTHER) {
				return CompletableFuture.completedFuture(false);
			}
			// A poll requested after a control must run behind it, even if a previous poll is active.
			this.inFlightPoll = null;
			token = this.generation;
			if (Thread.currentThread() != this.executorThread) {
				return CompletableFuture.supplyAsync(() -> sendControlSync(command, token), this.executor);
			}
		}
		return CompletableFuture.completedFuture(sendControlSync(command, token));
	}

	private LocalMediaState pollSync(long token, boolean reset) {
		if (token != this.generation) {
			return LocalMediaState.EMPTY;
		}
		if (reset) {
			destroyWindowsDaemon();
			this.lastWinStartAttemptMs = 0L;
		}
		LocalMediaState state;
		try {
			state = switch (OS) {
				case WINDOWS -> pollWindows(token, reset);
				case MAC -> pollMac();
				case LINUX -> pollLinux();
				case OTHER -> LocalMediaState.EMPTY;
			};
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Local media poll error: {}", e.getMessage());
			state = LocalMediaState.EMPTY;
		}
		synchronized (this.pollLock) {
			if (token != this.generation) {
				return LocalMediaState.EMPTY;
			}
			this.lastState = state;
			return state;
		}
	}

	private boolean sendControlSync(String command, long token) {
		if (token != this.generation) {
			return false;
		}
		try {
			return switch (OS) {
				case WINDOWS -> "OK".equals(sendWindowsLine(command, token));
				case MAC -> sendMacControl(command);
				case LINUX -> sendLinuxControl(command);
				case OTHER -> false;
			};
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Local media command {} failed: {}", command, e.getMessage());
			return false;
		}
	}

	// ==================== WINDOWS (SMTC + Core Audio) ====================

	private boolean ensureWindowsDaemon(long token) {
		if (token != this.generation) {
			return false;
		}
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
					"-EncodedCommand", encodedScript
			);
			pb.redirectErrorStream(false);
			pb.redirectError(ProcessBuilder.Redirect.DISCARD);
			Process p = pb.start();
			this.winProcess = p;
			if (token != this.generation) {
				destroyWindowsDaemon();
				return false;
			}
			BufferedWriter in = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
			BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
			this.winIn = in;
			this.winOut = out;

			// Wait for READY marker (bounded by watchdog so readLine() can never deadlock)
			final Process procRef = p;
			java.util.concurrent.ScheduledFuture<?> startWatch = this.watchdog.schedule(() -> {
				if (procRef.isAlive()) {
					procRef.destroyForcibly();
				}
			}, 12, TimeUnit.SECONDS);
			String line;
			boolean ready = false;
			try {
				long deadline = System.currentTimeMillis() + 12_000L;
				while (System.currentTimeMillis() < deadline && (line = out.readLine()) != null) {
					if ("READY".equals(line.trim())) {
						ready = true;
						break;
					}
				}
			} finally {
				startWatch.cancel(false);
			}

			if (!ready || !p.isAlive() || token != this.generation) {
				destroyWindowsDaemon();
				return false;
			}

			// Radio playback suspends Spotify polls. Release PowerShell after two idle minutes.
			this.idleWatch = this.watchdog.scheduleWithFixedDelay(() -> {
				if (p.isAlive() && System.nanoTime() - this.lastWindowsCommandNanos >= TimeUnit.MINUTES.toNanos(2)) {
					p.toHandle().destroyForcibly();
				}
			}, 2, 1, TimeUnit.MINUTES);
			return true;
		} catch (Exception e) {
			MineRadio6Client.LOGGER.debug("Failed to start Windows SMTC daemon: {}", e.getMessage());
			destroyWindowsDaemon();
			return false;
		}
	}

	private String sendWindowsLine(String cmd, long token) {
		this.lastWindowsCommandNanos = System.nanoTime();
		if (!ensureWindowsDaemon(token)) {
			return null;
		}
		final Process procRef = this.winProcess;
		java.util.concurrent.ScheduledFuture<?> readWatch = this.watchdog.schedule(() -> {
			if (procRef != null && procRef.isAlive()) {
				MineRadio6Client.LOGGER.debug("Windows SMTC daemon timed out on '{}', restarting bridge.", cmd);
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

	private LocalMediaState pollWindows(long token, boolean reset) {
		// Idle auto-discovery must not launch a full PowerShell process on every game start.
		// Manual refresh and controls deliberately bypass this best-effort process check.
		if (this.winProcess != null && !this.winProcess.isAlive()) {
			destroyWindowsDaemon();
		}
		if (!reset && this.winProcess == null) {
			long now = System.currentTimeMillis();
			if (now < this.nextProcessCheckMs) {
				return LocalMediaState.EMPTY;
			}
			this.nextProcessCheckMs = now + 3000L;
			try (var processes = ProcessHandle.allProcesses()) {
				if (processes.noneMatch(p -> p.info().command().map(LocalMediaProvider::isSpotifyExecutable).orElse(false))) {
					return LocalMediaState.EMPTY;
				}
			} catch (SecurityException | UnsupportedOperationException ignored) {
				// A restricted process list should not disable the bridge.
			}
		}
		String line = sendWindowsLine("POLL", token);
		try {
			return parseWindowsPoll(line, this.lastState);
		} catch (RuntimeException ex) {
			// A malformed reply invalidates the daemon's SAME and artwork assumptions.
			destroyWindowsDaemon();
			MineRadio6Client.LOGGER.debug("Invalid Windows media reply: {}", ex.getClass().getSimpleName());
			return LocalMediaState.EMPTY;
		}
	}

	private static boolean isSpotifyExecutable(String path) {
		int start = path.lastIndexOf('\\') + 1;
		String name = "Spotify.exe";
		return path.length() - start == name.length() && path.regionMatches(true, start, name, 0, name.length());
	}

	static LocalMediaState parseWindowsPoll(String line, LocalMediaState previous) {
		if (line == null || "NONE".equals(line) || "ERROR".equals(line)) {
			return LocalMediaState.EMPTY;
		}
		if ("SAME".equals(line)) {
			return previous;
		}
		// Only metadata goes through JSON. A tab-delimited thumbnail is sent once per track.
		int tab = line.indexOf('\t');
		JsonObject obj = JsonParser.parseString(tab < 0 ? line : line.substring(0, tab)).getAsJsonObject();
		boolean playing = getBool(obj, "playing");
		String title = getStr(obj, "title");
		String artist = getStr(obj, "artist");
		String album = getStr(obj, "album");
		int vol = obj.has("vol") && !obj.get("vol").isJsonNull() ? obj.get("vol").getAsInt() : -1;
		String artUrl = "";
		if (tab >= 0 && tab + 1 < line.length()) {
			artUrl = "data:image/png;base64," + line.substring(tab + 1);
		} else if (title.equals(previous.title()) && artist.equals(previous.artist()) && album.equals(previous.album())) {
			artUrl = previous.artUrl();
		}
		return new LocalMediaState(true, playing, title, artist, album, artUrl, vol);
	}

	private void abortWindowsDaemon() {
		Process p = this.winProcess;
		if (p != null && p.isAlive()) {
			p.toHandle().destroyForcibly();
		}
	}

	private void destroyWindowsDaemon() {
		if (this.idleWatch != null) {
			this.idleWatch.cancel(false);
			this.idleWatch = null;
		}
		abortWindowsDaemon();
		this.winProcess = null;
		try {
			if (this.winIn != null) this.winIn.close();
		} catch (java.io.IOException ignored) {
		}
		try {
			if (this.winOut != null) this.winOut.close();
		} catch (java.io.IOException ignored) {
		}
		this.winIn = null;
		this.winOut = null;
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
		String script = "if not (application \"Spotify\" is running) then return \"0\"\n"
				+ "tell application \"Spotify\" to " + action + "\nreturn \"1\"";
		return "1".equals(runQuickCommand("osascript", "-e", script));
	}

	// ==================== LINUX (playerctl / MPRIS2) ====================

	private LocalMediaState pollLinux() {
		String out = runQuickCommand(
				"playerctl", "-p", "spotify", "metadata",
				"--format", "{{status}}||{{title}}||{{artist}}||{{album}}||{{mpris:artUrl}}||{{volume}}"
		);
		if (out == null || out.isBlank() || !out.contains("||")) {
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
			return runQuickCommand("playerctl", "-p", "spotify", "play") != null
					|| runDbusMpris("Play");
		}
		if ("PAUSE".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "pause") != null
					|| runDbusMpris("Pause");
		}
		if ("TOGGLE".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "play-pause") != null
					|| runDbusMpris("PlayPause");
		}
		if ("NEXT".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "next") != null
					|| runDbusMpris("Next");
		}
		if ("PREV".equals(command)) {
			return runQuickCommand("playerctl", "-p", "spotify", "previous") != null
					|| runDbusMpris("Previous");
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
			p = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start();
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

	private static boolean getBool(JsonObject obj, String key) {
		return obj.has(key) && !obj.get(key).isJsonNull() && obj.get(key).getAsBoolean();
	}

	private static String getStr(JsonObject obj, String key) {
		return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
	}

	private static OsType detectOs() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.startsWith("win")) {
			return OsType.WINDOWS;
		}
		if (os.contains("mac") || os.contains("darwin")) {
			return OsType.MAC;
		}
		if (os.contains("nux") || os.contains("nix")) {
			return OsType.LINUX;
		}
		return OsType.OTHER;
	}

	// Keep the UTF-16LE Base64 command below CreateProcess's 32,767-character limit.
	static final String WINDOWS_DAEMON_SCRIPT = """
			$ErrorActionPreference = 'Stop'
			$ProgressPreference = 'SilentlyContinue'
			[Console]::InputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
			Add-Type -AssemblyName System.Runtime.WindowsRuntime
			$managerType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager,Windows.Media.Control,ContentType=WindowsRuntime]
			$propsType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties,Windows.Media.Control,ContentType=WindowsRuntime]
			$streamType = [Windows.Storage.Streams.IRandomAccessStreamWithContentType,Windows.Storage.Streams,ContentType=WindowsRuntime]
			$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
			  $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
			})[0]
			$tasks = @{}
			function Await($op, $type, $ms) {
			  if (!$tasks[$type]) { $tasks[$type] = $asTask.MakeGenericMethod($type) }
			  $task = $tasks[$type].Invoke($null, @($op))
			  if ($task.Wait($ms)) { return $task.Result }
			  return $null
			}

			function Get-Volume($pct) {
			  if ($null -eq $script:audioReady) {
			    $script:audioReady = $false
			    try {
			      Add-Type -TypeDefinition @'
			using System;
			using System.Diagnostics;
			using System.Runtime.InteropServices;
			public static class MR6SpotifyVol {
			  [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] private class MMDeviceEnumerator {}
			  [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
			  private interface IMMDeviceEnumerator { [PreserveSig] int EnumAudioEndpoints(int flow, int mask, out IMMDeviceCollection devices); }
			  [ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
			  private interface IMMDeviceCollection { [PreserveSig] int GetCount(out int n); [PreserveSig] int Item(int i, out IMMDevice d); }
			  [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
			  private interface IMMDevice { [PreserveSig] int Activate(ref Guid iid, int cls, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o); }
			  [ComImport, Guid("77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
			  private interface IAudioSessionManager2 { int N1(); int N2(); [PreserveSig] int GetSessionEnumerator(out IAudioSessionEnumerator e); }
			  [ComImport, Guid("E2F5BB11-0570-40CA-ACDD-3AA01277DEE8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
			  private interface IAudioSessionEnumerator { [PreserveSig] int GetCount(out int c); [PreserveSig] int GetSession(int i, out IAudioSessionControl2 s); }
			  [ComImport, Guid("BFB7FF88-7239-4FC9-8FA2-07C950BE9C6D"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
			  private interface IAudioSessionControl2 {
			    [PreserveSig] int GetState(out int state);
			    int N1(); int N2(); int N3(); int N4(); int N5(); int N6(); int N7(); int N8(); int N9(); int N10();
			    [PreserveSig] int GetProcessId(out uint pid);
			  }
			  [ComImport, Guid("87CE5498-68D6-44E5-9215-6DA47EF883D8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
			  private interface ISimpleAudioVolume {
			    [PreserveSig] int SetMasterVolume(float lvl, ref Guid ctx);
			    [PreserveSig] int GetMasterVolume(out float lvl);
			  }

			  static void Release(object o) {
			    if (o != null && Marshal.IsComObject(o)) Marshal.ReleaseComObject(o);
			  }

			  // Negative pct reads the active session, non-negative writes all Spotify sessions.
			  public static int Volume(int pct) {
			    IMMDeviceEnumerator en = null;
			    IMMDeviceCollection devices = null;
			    int result = -1;
			    try {
			      en = (IMMDeviceEnumerator)new MMDeviceEnumerator();
			      int n;
			      if (en.EnumAudioEndpoints(0, 1, out devices) < 0 || devices.GetCount(out n) < 0) return -1;
			      for (int i = 0; i < n; i++) {
			        IMMDevice dev = null;
			        try {
			          if (devices.Item(i, out dev) >= 0 && Visit(dev, pct, ref result)) break;
			        } catch {} finally { Release(dev); }
			      }
			    } catch {} finally {
			      Release(devices);
			      Release(en);
			    }
			    return result;
			  }

			  static bool Visit(IMMDevice dev, int pct, ref int result) {
			    object mgr = null;
			    IAudioSessionEnumerator sessions = null;
			    try {
			      Guid iid = typeof(IAudioSessionManager2).GUID, ctx = Guid.Empty;
			      int n;
			      if (dev.Activate(ref iid, 23, IntPtr.Zero, out mgr) < 0 ||
			          ((IAudioSessionManager2)mgr).GetSessionEnumerator(out sessions) < 0 ||
			          sessions.GetCount(out n) < 0) return false;
			      for (int i = 0; i < n; i++) {
			        IAudioSessionControl2 c = null;
			        try {
			          uint pid;
			          int state;
			          if (sessions.GetSession(i, out c) < 0 || c.GetState(out state) < 0 || state == 2 ||
			              c.GetProcessId(out pid) < 0 || pid == 0) continue;
			          using (var p = Process.GetProcessById((int)pid)) {
			            if (!p.ProcessName.Equals("Spotify", StringComparison.OrdinalIgnoreCase)) continue;
			          }
			          var v = c as ISimpleAudioVolume;
			          if (v == null) continue;
			          float level;
			          if (pct >= 0) {
			            if (v.SetMasterVolume(Math.Min(100, pct) / 100f, ref ctx) >= 0) result = pct;
			          } else if (v.GetMasterVolume(out level) >= 0) {
			            result = (int)Math.Round(level * 100f);
			            if (state == 1) return true;
			          }
			        } catch {} finally { Release(c); } // v is the same COM wrapper.
			      }
			    } finally {
			      Release(sessions);
			      Release(mgr);
			    }
			    return false;
			  }
			}
			'@
			      $script:audioReady = $true
			    } catch {}
			  }
			  if (!$script:audioReady) { return -1 }
			  return [MR6SpotifyVol]::Volume($pct)
			}

			function Get-SpotifySession {
			  if (!$script:mgr) { $script:mgr = Await ($managerType::RequestAsync()) $managerType 1800 }
			  if (!$script:mgr) { return $null }
			  $fallback = $null
			  foreach ($s in $script:mgr.GetSessions()) {
			    # Exclude web players (including browser PWAs) even when they're the current session.
			    if ($s.SourceAppUserModelId -notmatch '^(SpotifyAB\\.SpotifyMusic_[^!]+!Spotify|Spotify(\\.Desktop)?|(.+\\\\)?Spotify\\.exe)$') { continue }
			    try {
			      $status = $s.GetPlaybackInfo().PlaybackStatus
			      if ($status -eq 'Playing') { return $s }
			      if ($status -eq 'Paused' -or (!$fallback -and $status -ne 'Closed')) { $fallback = $s }
			    } catch {}
			  }
			  return $fallback
			}

			$asStream = ([IO.WindowsRuntimeStreamExtensions].GetMethods() | Where-Object {
			  $_.Name -eq 'AsStream' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IRandomAccessStream'
			})[0]
			function Read-Thumb($ref) {
			  $raw = $stream = $null
			  try {
			    $raw = Await ($ref.OpenReadAsync()) $streamType 1200
			    if (!$raw) { return $null }
			    $stream = $asStream.Invoke($null, @($raw))
			    $size = $stream.Length
			    if ($size -gt 0 -and $size -le 1500000) {
			      $bytes = [IO.BinaryReader]::new($stream).ReadBytes([int]$size)
			      if ($bytes.Length -eq $size) { return [Convert]::ToBase64String($bytes) }
			    }
			  } catch {} finally {
			    if ($stream) { $stream.Dispose() } elseif ($raw) { try { ([IDisposable]$raw).Dispose() } catch {} }
			  }
			}

			$clock = [Diagnostics.Stopwatch]::StartNew()
			function Read-Spotify($s) {
			  if (!$s) {
			    $script:last = $null
			    $script:nextVol = 0
			    return 'NONE'
			  }
			  $playing = $s.GetPlaybackInfo().PlaybackStatus -eq 'Playing'
			  $props = Await ($s.TryGetMediaPropertiesAsync()) $propsType 1800
			  if (!$props) { throw 'No properties' }
			  $title, $artist, $album = $props.Title, $props.Artist, $props.AlbumTitle
			  $same = $last -and $title -ceq $last.title -and $artist -ceq $last.artist -and $album -ceq $last.album
			  if (!$same) { $script:nextThumb = 0 }
			  if ($clock.ElapsedMilliseconds -ge $nextVol) {
			    $script:vol = Get-Volume -1
			    $script:nextVol = $clock.ElapsedMilliseconds + 4000
			  }
			  $thumb = $null
			  if ($clock.ElapsedMilliseconds -ge $nextThumb -and $props.Thumbnail) {
			    $thumb = Read-Thumb $props.Thumbnail
			    $script:nextThumb = if ($thumb) { [long]::MaxValue } else { $clock.ElapsedMilliseconds + 2500 }
			  }
			  if ($same -and !$thumb -and $playing -eq $last.playing -and $vol -eq $last.vol) { return 'SAME' }
			  $script:last = @{ playing=$playing; title=$title; artist=$artist; album=$album; vol=$vol }
			  $json = ConvertTo-Json -InputObject $last -Compress
			  if ($thumb) { return $json + [char]9 + $thumb }
			  return $json
			}

			function Skip($s, $cmd) {
			  if ($cmd -eq 'NEXT') { return Await ($s.TrySkipNextAsync()) ([bool]) 1200 }
			  return Await ($s.TrySkipPreviousAsync()) ([bool]) 1200
			}

			function Control($s, $cmd) {
			  if (!$s) { return $false }
			  if ($cmd.StartsWith('VOL ')) {
			    $result = Get-Volume ([int]$cmd.Substring(4))
			    if ($result -lt 0) { return $false }
			    $script:vol = $result
			    $script:nextVol = $clock.ElapsedMilliseconds + 1000
			    return $true
			  }
			  $idle = $s.GetPlaybackInfo().PlaybackStatus -ne 'Playing'
			  if ($cmd -eq 'TOGGLE') { $cmd = if ($idle) { 'PLAY' } else { 'PAUSE' } }
			  if ($cmd -eq 'PLAY') { return Await ($s.TryPlayAsync()) ([bool]) 2200 }
			  if ($cmd -eq 'PAUSE') { return Await ($s.TryPauseAsync()) ([bool]) 2200 }
			  if ($cmd -ne 'NEXT' -and $cmd -ne 'PREV') { return $false }
			  $ok = Skip $s $cmd
			  if ($idle -and $null -ne $ok) {
			    $started = Await ($s.TryPlayAsync()) ([bool]) 900
			    # Retry only a definite refusal. A timeout might already have advanced the track.
			    if (!$ok -and $started) {
			      Start-Sleep -Milliseconds 120
			      $ok = Skip $s $cmd
			      if ($false -eq $ok) { $null = Await ($s.TryPauseAsync()) ([bool]) 600 }
			    }
			  }
			  return $ok
			}

			$script:mgr = Await ($managerType::RequestAsync()) $managerType 2500
			[Console]::Out.WriteLine('READY')
			while ($null -ne ($cmd = [Console]::In.ReadLine())) {
			  if ($cmd -eq 'QUIT') { break }
			  try {
			    $session = Get-SpotifySession
			    if ($cmd -eq 'POLL') { $reply = Read-Spotify $session }
			    elseif (Control $session $cmd) { $reply = 'OK' }
			    else { $reply = 'FAIL' }
			  } catch {
			    $script:mgr = $script:last = $null
			    $reply = 'ERROR'
			  }
			  [Console]::Out.WriteLine($reply)
			  # Allow a brief gap while tracks change or the desktop app reopens.
			  if ($reply -eq 'NONE') {
			    $misses++
			    if ($misses -ge 2) {
			      $misses = 0
			      try {
			        $players = [Diagnostics.Process]::GetProcessesByName('Spotify')
			        if (!$players) { break }
			        foreach ($player in $players) { $player.Dispose() }
			      } catch {}
			    }
			  } else { $misses = 0 }
			  $reply = $session = $null
			}
			""";
}
