package com.mineradio6.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mineradio6.MineRadio6Client;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public final class MineRadioConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static File configFile = new File("config", "mineradio6.json");

	public float volume = 0.65F;
	public boolean showTrackToasts = true;
	public boolean showSpotifyCoverArt = true;
	public boolean duckVanillaMusic = true;
	public boolean holdToOpen = false;
	public int lastStationIndex = 0;

	public List<RadioStation> customStations = new ArrayList<RadioStation>();
	public String spotifyClientId = "";
	public String spotifyRefreshToken = "";

	public static void initConfigDir(File configDir) {
		if (configDir != null) {
			configFile = new File(configDir, "mineradio6.json");
		}
	}

	public static MineRadioConfig load() {
		if (configFile.exists()) {
			try {
				String json = new String(Files.readAllBytes(configFile.toPath()), StandardCharsets.UTF_8);
				MineRadioConfig loaded = GSON.fromJson(json, MineRadioConfig.class);
				if (loaded != null) {
					loaded.sanitize();
					return loaded;
				}
			} catch (Exception e) {
				MineRadio6Client.LOGGER.warn("Failed to read {}, using defaults.", configFile, e);
			}
		}
		MineRadioConfig defaults = new MineRadioConfig();
		defaults.save();
		return defaults;
	}

	public List<RadioStation> getAllStations() {
		List<RadioStation> list = new ArrayList<RadioStation>(RadioStation.defaults());
		if (this.customStations != null) {
			list.addAll(this.customStations);
		}
		return list;
	}

	public boolean hasCustomStreamUrl(String url) {
		if (this.customStations == null || url == null) {
			return false;
		}
		String trimmed = url.trim();
		for (RadioStation s : this.customStations) {
			if (s.streamUrl().equalsIgnoreCase(trimmed)) {
				return true;
			}
		}
		return false;
	}

	public void addCustomStation(RadioStation station) {
		if (this.customStations == null) {
			this.customStations = new ArrayList<RadioStation>();
		}
		if (!hasCustomStreamUrl(station.streamUrl())) {
			this.customStations.add(station);
			save();
		}
	}

	public void addCustomStation(String name, String streamUrl) {
		String cleanName = name == null || name.trim().isEmpty() ? "CUSTOM FM" : name.trim().toUpperCase();
		String id = "custom_" + Math.abs((cleanName + streamUrl).hashCode());
		String top = cleanName.length() > 7 ? cleanName.substring(0, 7) : cleanName;
		addCustomStation(new RadioStation(
				id, cleanName, "Custom Live Stream", top, "LIVE",
				streamUrl.trim(), 0xFF2E3A59, 0xFF151B2B, 0xFF52E5A8, ""
		));
	}

	public boolean isCustomStationIndex(int combinedIndex) {
		int defaultCount = RadioStation.defaults().size();
		return combinedIndex >= defaultCount && combinedIndex < defaultCount + this.customStations.size();
	}

	public void removeCustomStation(int customIdx) {
		if (this.customStations != null && customIdx >= 0 && customIdx < this.customStations.size()) {
			this.customStations.remove(customIdx);
			save();
		}
	}

	public void removeCustomStationByCombinedIndex(int combinedIndex) {
		removeCustomStation(combinedIndex - RadioStation.defaults().size());
	}

	private void sanitize() {
		this.volume = Math.max(0.0F, Math.min(1.0F, this.volume));
		if (this.customStations == null) {
			this.customStations = new ArrayList<RadioStation>();
		}
		if (this.spotifyClientId == null) {
			this.spotifyClientId = "";
		}
		if (this.spotifyRefreshToken == null) {
			this.spotifyRefreshToken = "";
		}
		int maxIdx = Math.max(0, getAllStations().size() - 1);
		this.lastStationIndex = Math.max(0, Math.min(maxIdx, this.lastStationIndex));
	}

	public void save() {
		this.sanitize();
		try {
			File parent = configFile.getParentFile();
			if (parent != null && !parent.exists()) {
				parent.mkdirs();
			}
			Files.write(configFile.toPath(), GSON.toJson(this).getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			MineRadio6Client.LOGGER.warn("Failed to save {}", configFile, e);
		}
	}
}
