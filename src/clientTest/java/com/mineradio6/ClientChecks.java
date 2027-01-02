package com.mineradio6;

public final class ClientChecks {
	public static void main(String[] args) throws Exception {
		// Client checks run with no game, sound device, or Spotify account required.
		SpotifyPlaybackTest.run();
		com.mineradio6.provider.LocalMediaProviderTest.run();
		com.mineradio6.provider.SpotifyProviderTest.run();
		com.mineradio6.ui.RadioLayoutTest.run();
		com.mineradio6.audio.RadioStreamTest.main(args);
		com.mineradio6.ui.CoverArtCacheTest.main(args);
	}
}
