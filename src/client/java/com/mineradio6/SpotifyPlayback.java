package com.mineradio6;

import com.mineradio6.provider.SpotifyProvider.NowPlaying;
import com.mineradio6.provider.SpotifyProvider.Playback;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Client-thread owner of Spotify polling, post-command retries and publication order. */
final class SpotifyPlayback {
	enum Action { PLAY, PAUSE, SKIP, CONTEXT }

	interface Listener {
		void publish(Playback snapshot, boolean forceToast);
		void failed(String message);
	}

	private final Executor client;
	private final LongSupplier clock;
	private final Function<Boolean, CompletableFuture<Playback>> fetch;
	private final Listener listener;
	private CompletableFuture<Void> commands = CompletableFuture.completedFuture(null);
	private CompletableFuture<Playback> polling;
	private Consumer<Playback> onRefresh;
	private NowPlaying previous;
	private Action pending;
	private long revision;
	private long session;
	private long nextPoll;
	private long retryUntil;
	private int retries;

	SpotifyPlayback(Executor client, LongSupplier clock, Function<Boolean, CompletableFuture<Playback>> fetch,
			Listener listener) {
		this.client = client;
		this.clock = clock;
		this.fetch = fetch;
		this.listener = listener;
	}

	void invalidate() {
		this.revision++;
		this.session++;
		this.polling = null;
		this.pending = null;
		this.onRefresh = null;
		this.previous = null;
		this.nextPoll = 0;
	}

	void replaceProvider() {
		invalidate();
		// The old provider is closed. Its commands cannot target the new session.
		this.commands = CompletableFuture.completedFuture(null);
	}

	void request() {
		if (this.pending == null && this.polling == null) {
			this.nextPoll = 0;
		}
	}

	void refresh(Consumer<Playback> callback) {
		this.revision++;
		this.pending = null;
		this.onRefresh = callback;
		this.nextPoll = 0;
		// A manual reset must be able to unblock a wedged desktop read.
		this.polling = null;
	}

	boolean pausing() {
		return this.pending == Action.PAUSE;
	}

	boolean expectsPlayback(boolean current) {
		return switch (this.pending) {
			case PLAY, CONTEXT, SKIP -> true;
			case PAUSE -> false;
			case null -> current;
		};
	}

	void command(Action action, Supplier<CompletableFuture<Boolean>> task, Consumer<Boolean> feedback) {
		long id = ++this.revision;
		long owner = this.session;
		this.pending = action;
		this.onRefresh = null;
		// Preserve the order of rapid key presses, including asynchronous Web API commands.
		this.commands = this.commands.thenComposeAsync(ignored ->
				owner == this.session ? task.get() : CompletableFuture.completedFuture(false), this.client)
				.handleAsync((accepted, error) -> {
					if (id == this.revision) {
						boolean ok = Boolean.TRUE.equals(accepted) && error == null;
						this.retries = 0;
						this.nextPoll = this.clock.getAsLong() + (ok ? 260 : 0);
						this.retryUntil = this.nextPoll + 2300;
						if (!ok) {
							this.pending = null;
							this.listener.failed("Spotify command unavailable");
						}
						if (feedback != null) {
							feedback.accept(ok);
						}
					}
					return null;
				}, this.client);
	}

	void tick(long intervalMs, boolean liveRadio) {
		long now = this.clock.getAsLong();
		if (this.polling != null || !this.commands.isDone() || now < this.nextPoll
				|| (liveRadio && this.onRefresh == null && this.pending == null)) {
			return;
		}
		long id = this.revision;
		Consumer<Playback> refresh = this.onRefresh;
		this.onRefresh = null;
		this.nextPoll = now + intervalMs;
		CompletableFuture<Playback> request = this.fetch.apply(refresh != null);
		this.polling = request;
		request.whenCompleteAsync((snapshot, error) -> {
			if (this.polling == request) {
				this.polling = null;
			}
			if (id != this.revision) {
				return;
			}
			long received = this.clock.getAsLong();
			NowPlaying track = snapshot == null ? null : snapshot.track();
			if (this.pending != null && this.retries < 5 && received < this.retryUntil
					&& (error != null || !settled(track))) {
				this.nextPoll = received + 300 + 35 * this.retries++;
				return;
			}
			Action completed = this.pending;
			this.pending = null;
			if (snapshot != null && error == null) {
				this.previous = track;
				this.listener.publish(snapshot, completed == Action.SKIP);
			}
			if (completed != null) {
				if (error != null || (track == null && completed != Action.PAUSE)) {
					this.listener.failed("No Spotify playback detected");
				} else if (completed == Action.PAUSE && track != null && track.playing()) {
					this.listener.failed("Spotify did not pause");
				} else if (completed == Action.PLAY && track != null && !track.playing()) {
					this.listener.failed("Spotify did not resume");
				}
			}
			if (refresh != null) {
				refresh.accept(snapshot);
			}
		}, this.client);
	}

	private boolean settled(NowPlaying track) {
		return switch (this.pending) {
			case PAUSE -> track == null || !track.playing();
			case PLAY -> track != null && track.playing();
			case CONTEXT, SKIP -> track != null && (this.pending == Action.SKIP || track.playing())
					&& (this.previous == null || !track.title().equals(this.previous.title())
					|| !track.artist().equals(this.previous.artist()));
		};
	}
}
