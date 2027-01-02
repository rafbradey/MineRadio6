package com.mineradio6.provider;

import com.mineradio6.provider.LocalMediaProvider.LocalMediaState;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Regression checks for local bridge framing. These do not interact with the OS player. */
public final class LocalMediaProviderTest {
	public static void run() {
		int encoded = Base64.getEncoder().encode(LocalMediaProvider.WINDOWS_DAEMON_SCRIPT.getBytes(StandardCharsets.UTF_16LE)).length;
		check(encoded + 256 < 32767, "PowerShell command exceeds Windows CreateProcess limit");

		String item = "spotify:playlist:0a1b2c3d4e5f6g7h8i9j0k";
		check(LocalMediaProvider.isSpotifyItemUri(item), "playlist URI");
		check(LocalMediaProvider.isSpotifyItemUri(item.replace("playlist", "track")), "track URI");
		check(!LocalMediaProvider.isSpotifyItemUri(item + "&extra"), "URI suffix");
		check(!LocalMediaProvider.isSpotifyItemUri("spotify:"), "empty URI");

		String metadata = "{\"title\":\"A\\tB\",\"artist\":\"Ω\",\"album\":\"Live\",\"playing\":true,\"vol\":35}";
		LocalMediaState first = LocalMediaProvider.parseWindowsPoll(metadata, LocalMediaState.EMPTY);
		check(first.detected() && first.playing() && first.volumePercent() == 35, "initial state");
		check(first.artUrl().isEmpty() && "A\tB".equals(first.title()), "missing thumbnail and escaped title");

		LocalMediaState art = LocalMediaProvider.parseWindowsPoll(metadata + "\tAQID", first);
		check("data:image/png;base64,AQID".equals(art.artUrl()), "late thumbnail");
		check(art == LocalMediaProvider.parseWindowsPoll("SAME", art), "unchanged state reused");
		LocalMediaState paused = LocalMediaProvider.parseWindowsPoll(metadata.replace("true", "false"), art);
		check(!paused.playing() && paused.artUrl() == art.artUrl(), "pause retains artwork");
		check(LocalMediaProvider.parseWindowsPoll(metadata.replace("Live", "Studio"), art).artUrl().isEmpty(), "album change clears artwork");
		check(LocalMediaProvider.parseWindowsPoll("NONE", art) == LocalMediaState.EMPTY, "desktop exit");
		check(LocalMediaProvider.parseWindowsPoll("ERROR", art) == LocalMediaState.EMPTY, "failed WinRT call");

		LocalMediaProvider bridge = new LocalMediaProvider();
		bridge.shutdown();
		bridge.shutdown();
		check(bridge.pollAsync().join() == LocalMediaState.EMPTY, "poll after shutdown");
		check(bridge.resetAndPollAsync().join() == LocalMediaState.EMPTY, "reset after shutdown");
		check(!bridge.nextAsync().join(), "control after shutdown");
	}

	private static void check(boolean ok, String message) {
		if (!ok) throw new AssertionError(message);
	}
}
