package com.mineradio6.config;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class RadioStation {
	private final String id;
	private final String name;
	private final String genre;
	private final String badgeTop;
	private final String badgeBottom;
	private final String streamUrl;
	private final int colorTop;
	private final int colorBottom;
	private final int accentColor;
	private final String imageUrl;

	public RadioStation(
			String id,
			String name,
			String genre,
			String badgeTop,
			String badgeBottom,
			String streamUrl,
			int colorTop,
			int colorBottom,
			int accentColor,
			String imageUrl
	) {
		this.id = id;
		this.name = name;
		this.genre = genre;
		this.badgeTop = badgeTop;
		this.badgeBottom = badgeBottom;
		this.streamUrl = streamUrl;
		this.colorTop = colorTop;
		this.colorBottom = colorBottom;
		this.accentColor = accentColor;
		this.imageUrl = imageUrl != null ? imageUrl : "";
	}

	public RadioStation(
			String id,
			String name,
			String genre,
			String badgeTop,
			String badgeBottom,
			String streamUrl,
			int colorTop,
			int colorBottom,
			int accentColor
	) {
		this(id, name, genre, badgeTop, badgeBottom, streamUrl, colorTop, colorBottom, accentColor, "");
	}

	public String id() { return this.id != null ? this.id : ""; }
	public String name() { return this.name != null ? this.name : "STATION"; }
	public String genre() { return this.genre != null ? this.genre : ""; }
	public String badgeTop() { return this.badgeTop != null ? this.badgeTop : "RADIO"; }
	public String badgeBottom() { return this.badgeBottom != null ? this.badgeBottom : "FM"; }
	public String streamUrl() { return this.streamUrl != null ? this.streamUrl : ""; }
	public int colorTop() { return this.colorTop; }
	public int colorBottom() { return this.colorBottom; }
	public int accentColor() { return this.accentColor; }
	public String safeImageUrl() { return this.imageUrl == null ? "" : this.imageUrl.trim(); }

	public static List<RadioStation> defaults() {
		return Collections.unmodifiableList(Arrays.asList(
				new RadioStation("nightride_fm", "NIGHTRIDE FM", "Synthwave & Outrun", "NIGHT", "RIDE",
						"https://stream.nightride.fm/nightride.mp3", 0xFFFF3FA4, 0xFFFFB830, 0xFFFFE66D,
						"https://nightride.fm/apple-touch-icon.png"),
				new RadioStation("somafm_lush", "SOMAFM LUSH", "Dream Pop & Chill Vocals", "SOMA", "LUSH",
						"https://ice2.somafm.com/lush-128-mp3", 0xFFE82C3C, 0xFF7D1128, 0xFFFF8FA3,
						"https://somafm.com/img3/lush-400.jpg"),
				new RadioStation("somafm_groovesalad", "GROOVE SALAD", "Ambient & Chill Beats", "GROOVE", "SALAD",
						"https://ice2.somafm.com/groovesalad-128-mp3", 0xFF1DB98A, 0xFF0E4D64, 0xFF72F2C8,
						"https://somafm.com/img3/groovesalad-400.jpg"),
				new RadioStation("somafm_u80s", "UNDERGROUND 80S", "Underground 80s & New Wave", "UNDER", "80S",
						"https://ice2.somafm.com/u80s-128-mp3", 0xFF2B6CF6, 0xFF7928CA, 0xFF66E4FF,
						"https://somafm.com/img3/u80s-400.png"),
				new RadioStation("somafm_7soul", "SEVEN INCH SOUL", "70s Soul & Funk Classics", "7-INCH", "SOUL",
						"https://ice2.somafm.com/7soul-128-mp3", 0xFF2B2118, 0xFF140E0A, 0xFFF5B731,
						"https://somafm.com/img3/7soul-400.jpg"),
				new RadioStation("somafm_vaporwaves", "VAPORWAVES", "Vaporwave & Future Funk", "VAPOR", "WAVES",
						"https://ice2.somafm.com/vaporwaves-128-mp3", 0xFFFF6EC7, 0xFF2CE3F5, 0xFFFFFFFF,
						"https://somafm.com/img3/vaporwaves-400.jpg"),
				new RadioStation("somafm_indiepop", "INDIE POP ROCKS!", "Indie & Alternative", "INDIE", "ROCKS",
						"https://ice2.somafm.com/indiepop-128-mp3", 0xFFE7B64C, 0xFF3976B8, 0xFFFFF3C4,
						"https://somafm.com/img3/indiepop-400.jpg"),
				new RadioStation("somafm_beatblender", "BEAT BLENDER", "Deep House & Downtempo", "BEAT", "BLENDER",
						"https://ice2.somafm.com/beatblender-128-mp3", 0xFF473BF0, 0xFFEC4899, 0xFFFCA5A5,
						"https://somafm.com/img3/beatblender-400.jpg"),
				new RadioStation("somafm_defcon", "DEF CON RADIO", "Electronic & Techno", "DEFCON", "RADIO",
						"https://ice2.somafm.com/defcon-128-mp3", 0xFF1A2922, 0xFF0A110E, 0xFF4ADE62,
						"https://somafm.com/img3/defcon-400.jpg")
		));
	}
}
