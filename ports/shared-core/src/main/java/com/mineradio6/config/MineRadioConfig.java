package com.mineradio6.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mineradio6.MineRadio6Client;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class MineRadioConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static Path configuredPath = Path.of("config", "mineradio6.json");

	public static void initConfigDir(Path configDir) {
		if (configDir != null) {
			configuredPath = configDir.resolve("mineradio6.json");
		}
	}

	private static Path configPath() {
		return configuredPath;
	}

	public float volume = 0.65F;
	public volatile boolean showTrackToasts = true;
	public boolean showSpotifyCoverArt = true;
	public boolean duckVanillaMusic = true;
	public boolean holdToOpen = false;
	public boolean slowMoWhileTuning = true;
	public float slowMoTickRate = 6.0F;
	public int lastStationIndex = 0;

	public List<RadioStation> customStations = new ArrayList<>();
	public volatile String spotifyClientId = "";
	public volatile String spotifyRefreshToken = "";

	public static MineRadioConfig load() {
		if (Files.exists(configPath())) {
			try {
				String json = Files.readString(configPath());
				MineRadioConfig loaded = GSON.fromJson(json, MineRadioConfig.class);
				if (loaded != null) {
					loaded.sanitize();
					loaded.customStations.removeIf(station -> station == null || station.streamUrl() == null
							|| station.streamUrl().isBlank() || station.name() == null || station.badgeTop() == null
							|| station.badgeBottom() == null);
					loaded.lastStationIndex = Math.min(loaded.lastStationIndex,
							RadioStation.defaults().size() + loaded.customStations.size() - 1);
					return loaded;
				}
			} catch (Exception e) {
				MineRadio6Client.LOGGER.warn("Failed to read {}, using defaults.", configPath(), e);
			}
		}
		MineRadioConfig defaults = new MineRadioConfig();
		defaults.save();
		return defaults;
	}

	public List<RadioStation> getAllStations() {
		List<RadioStation> list = new ArrayList<>(RadioStation.defaults());
		if (this.customStations != null) {
			list.addAll(this.customStations);
		}
		return list;
	}

	public boolean hasCustomStreamUrl(String url) {
		return customStationIndex(url) >= 0;
	}

	public int customStationIndex(String url) {
		if (this.customStations == null || url == null) {
			return -1;
		}
		String clean = url.trim();
		for (int i = 0; i < this.customStations.size(); i++) {
			if (clean.equalsIgnoreCase(this.customStations.get(i).streamUrl())) {
				return i;
			}
		}
		return -1;
	}

	public synchronized void addCustomStation(RadioStation station) {
		if (this.customStations == null) {
			this.customStations = new ArrayList<>();
		}
		if (!hasCustomStreamUrl(station.streamUrl())) {
			this.customStations.add(station);
			save();
		}
	}

	public void addCustomStation(String name, String streamUrl) {
		String cleanName = name == null || name.isBlank() ? "CUSTOM FM" : name.trim().toUpperCase();
		String id = "custom_" + Math.abs((cleanName + streamUrl).hashCode());
		String top = cleanName.length() > 7 ? cleanName.substring(0, 7) : cleanName;
		addCustomStation(new RadioStation(
				id,
				cleanName,
				"Custom Live Stream",
				top,
				"LIVE",
				streamUrl.trim(),
				0xFF2E3A59,
				0xFF151B2B,
				0xFF52E5A8
		));
	}

	public boolean isCustomStationIndex(int combinedIndex) {
		int defaultCount = RadioStation.defaults().size();
		return combinedIndex >= defaultCount && combinedIndex < defaultCount + this.customStations.size();
	}

	public synchronized void removeCustomStation(int customIdx) {
		if (this.customStations != null && customIdx >= 0 && customIdx < this.customStations.size()) {
			this.customStations.remove(customIdx);
			if (RadioStation.defaults().size() + customIdx <= this.lastStationIndex) {
				this.lastStationIndex = Math.max(0, this.lastStationIndex - 1);
			}
			save();
		}
	}

	public void removeCustomStationByCombinedIndex(int combinedIndex) {
		int defaultCount = RadioStation.defaults().size();
		removeCustomStation(combinedIndex - defaultCount);
	}

	private void sanitize() {
		this.volume = Float.isFinite(this.volume) ? Math.max(0.0F, Math.min(1.0F, this.volume)) : 0.65F;
		this.slowMoTickRate = Float.isFinite(this.slowMoTickRate) ? Math.max(2.0F, Math.min(15.0F, this.slowMoTickRate)) : 6.0F;
		if (this.customStations == null) {
			this.customStations = new ArrayList<>();
		}
		if (this.spotifyClientId == null) {
			this.spotifyClientId = "";
		}
		if (this.spotifyClientId.isBlank() || this.spotifyRefreshToken == null) {
			this.spotifyRefreshToken = "";
		}
		int maxIdx = RadioStation.defaults().size() + this.customStations.size() - 1;
		this.lastStationIndex = Math.max(0, Math.min(maxIdx, this.lastStationIndex));
	}

	public synchronized void save() {
		this.sanitize();
		Path path = configPath();
		try {
			Files.createDirectories(path.getParent());
			Files.writeString(path, GSON.toJson(this));
		} catch (IOException e) {
			MineRadio6Client.LOGGER.warn("Failed to save {}", path, e);
		}
	}
}
