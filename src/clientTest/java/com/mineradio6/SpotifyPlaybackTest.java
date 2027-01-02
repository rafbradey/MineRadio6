package com.mineradio6;

import com.mineradio6.provider.SpotifyProvider.NowPlaying;
import com.mineradio6.provider.SpotifyProvider.Playback;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Controllable clock and futures exercise races without sleeping or touching desktop media. */
final class SpotifyPlaybackTest implements SpotifyPlayback.Listener {
	private long now;
	private int forced, failed;
	private final List<Playback> events = new ArrayList<>();
	private final List<CompletableFuture<Playback>> polls = new ArrayList<>();
	private final SpotifyPlayback player = new SpotifyPlayback(Runnable::run, () -> now, reset -> {
		var request = new CompletableFuture<Playback>();
		polls.add(request);
		return request;
	}, this);

	@Override
	public void publish(Playback snapshot, boolean forceToast) {
		if (forceToast) forced++;
		events.add(snapshot);
	}

	@Override
	public void failed(String message) {
		failed++;
	}

	private void tick(long millis) {
		this.now += millis;
		this.player.tick(2500, false);
	}

	private static Playback song(String artist, boolean playing) {
		return new Playback(new NowPlaying("Title", artist, playing, ""), true, "Album", null, 50, false, "");
	}

	private void runChecks() {
		var first = song("Artist A", true);
		var second = song("Artist B", true);
		tick(0);
		for (int i = 0; i < 100; i++) {
			player.request();
			tick(40);
		}
		assert polls.size() == 1 : "Concurrent poll";
		polls.getFirst().complete(first);
		tick(50);
		var old = polls.getLast();
		var command = new CompletableFuture<Boolean>();
		var order = new ArrayList<Integer>();
		player.command(SpotifyPlayback.Action.SKIP, () -> {
			order.add(1);
			return command;
		}, null);
		player.command(SpotifyPlayback.Action.SKIP, () -> {
			order.add(2);
			return CompletableFuture.completedFuture(true);
		}, null);
		old.complete(song("Stale", true));
		tick(600);
		assert events.size() == 1 && polls.size() == 2 && order.equals(List.of(1));
		command.complete(true);
		assert order.equals(List.of(1, 2));
		tick(260);
		polls.getLast().complete(first);
		assert forced == 0 && events.size() == 1 : "Previous title flashed during skip";
		tick(300);
		polls.getLast().complete(second);
		assert forced == 1 && events.getLast() == second : "Same title, different artist missed";
		player.command(SpotifyPlayback.Action.SKIP, () -> CompletableFuture.completedFuture(true), null);
		for (int i = 0; i < 6; i++) {
			tick(450);
			polls.getLast().complete(second);
		}
		assert forced == 2 : "Previous/restart needs feedback even on the same song";
		player.command(SpotifyPlayback.Action.PAUSE, () -> CompletableFuture.completedFuture(true), null);
		tick(260);
		polls.getLast().complete(second);
		assert player.expectsPlayback(true) == false;
		tick(310);
		polls.getLast().complete(song("Artist B", false));
		assert !events.getLast().track().playing();
		tick(2500);
		polls.getLast().completeExceptionally(new IllegalStateException());
		assert !events.getLast().track().playing() && failed == 0;
		tick(2500);
		polls.getLast().complete(second);
		assert events.getLast() == second : "Manual resume";
		tick(2500);
		old = polls.getLast();
		player.invalidate();
		int count = events.size();
		player.tick(2500, true);
		assert polls.getLast() == old : "Unexpected live-radio poll";
		player.refresh(snapshot -> { assert snapshot == first; });
		player.tick(2500, true);
		polls.getLast().complete(first);
		old.complete(second);
		assert events.size() == count + 1 && events.getLast() == first;
		player.command(SpotifyPlayback.Action.SKIP, () -> CompletableFuture.failedFuture(new IllegalStateException()), null);
		assert failed == 1;
		player.command(SpotifyPlayback.Action.PLAY, () -> CompletableFuture.completedFuture(true), null);
		tick(260);
		player.invalidate();
		polls.getLast().complete(second);
		assert events.getLast() == first : "Old session published after disconnect";

		var oldCommand = new CompletableFuture<Boolean>();
		player.command(SpotifyPlayback.Action.SKIP, () -> oldCommand, null);
		assert player.expectsPlayback(false) : "An idle skip may resume desktop playback";
		player.replaceProvider();
		int before = polls.size();
		tick(0);
		assert polls.size() == before + 1 : "Retired session blocked the new provider";
		polls.getLast().complete(first);
		oldCommand.complete(false);
		assert failed == 1 : "Retired command reported a failure";
		player.command(SpotifyPlayback.Action.PAUSE, () -> CompletableFuture.completedFuture(true), null);
		tick(3000);
		polls.getLast().complete(first);
		assert failed == 2 : "A refused pause should have visible feedback";
	}

	static void run() {
		new SpotifyPlaybackTest().runChecks();
		System.out.println("Spotify polling, skip, pause, refresh and session race checks passed.");
	}
}
