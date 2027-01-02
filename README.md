<div align="center">

<img src="assets/icon.png" alt="MineRadio 6 Icon" width="160" />

# MineRadio 6

**GTA 6-style live internet radio HUD for Minecraft (Fabric · NeoForge · Forge)**

[![Download Latest Release](https://img.shields.io/badge/Download-Latest%20JAR-1DB954?style=for-the-badge&logo=github)](https://github.com/rafbradey/MineRadio6/releases/latest)
[![Report an Issue](https://img.shields.io/badge/Report-Issue-FF3FA4?style=for-the-badge&logo=github)](https://github.com/rafbradey/MineRadio6/issues)

*MineRadio 6 Releases, Screenshots, Setup Guide & Issue Tracker — Original Code & Mod Assets: Copyright © 2026 raf5000 (All Rights Reserved — personal edits/PRs, external mod dependencies & official-link modpacks permitted; no reuploads or monetization). Third-party radio streams, station icons/logos, album art & Spotify belong to their respective owners.*

</div>

---

## About MineRadio 6

Press **`R`** anywhere in Minecraft to open a sleek **GTA 6-style radio wheel HUD**. Tune into 9 curated ad-free 24/7 internet radio stations, discover **40,000+ live stations worldwide** with pixel-art country flags, pin your favorites, or control **Spotify Desktop** right out of the box (works with **Spotify Free** with zero setup, plus optional API connect for browsing playlists)—all while moving (`WASD`) in optional singleplayer slow-motion.

- **Client-side only** — works in singleplayer and on any vanilla or modded multiplayer server.
- **Zero external dependencies** — pure-Java MP3 streaming built right into the JAR (~320 KB).
- **Supported Versions & Loaders:**

| Minecraft Version | Loaders | Popular Servers / Notes | Slow-Mo Tuning |
| :--- | :--- | :--- | :--- |
| **`26.4` / `26.4.1`** | **Fabric** · **NeoForge** | Latest Minecraft | Supported (Singleplayer) |
| **`1.21.11`** | **Fabric** · **NeoForge** | Modern Hypixel SkyBlock · Wynncraft | Supported (Singleplayer) |
| **`1.21.4`** | **Fabric** · **NeoForge** | **2b2t** · Modern Fabric SMPs | Supported (Singleplayer) |
| **`1.21.1`** | **Fabric** · **NeoForge** | Modded 1.21.1 Modpacks | Supported (Singleplayer) |
| **`1.20.1`** | **Fabric** · **Forge** | Classic 1.20.1 Modpacks | N/A *(tick rate API added in 1.20.3)* |
| **`1.8.9`** | **Forge** *(Java 8)* | Classic **Hypixel PvP / Bedwars** | N/A *(tick rate API added in 1.20.3)* |

---

## Screenshots & How It's Used

### GTA 6 Slow-Mo Tuning in Action
Press **`R`** even mid-air or on the move — singleplayer smoothly drops into GTA-style **`SLO-MO`** while you switch channels, then snaps right back to full speed when you close the wheel.

![MineRadio 6 GTA Slow-Mo Showcase](assets/screenshots/slomo-showcase.gif)

### 1. Live Radio Wheel (`RADIO`)
Press **`R`** to open the wheel, scroll or press **`Q` / `E`** to flip stations, adjust the synced volume bar, and keep moving while singleplayer slows into GTA-style `SLO-MO`.

![MineRadio 6 Live Radio Wheel](assets/screenshots/radio-tab.png)

### 2. Discover 40,000+ Global Stations (`DISCOVER`)
Pick a 1-click genre chip (`Lo-Fi`, `Hip-Hop`, `Synth`, `Pop`, `Jazz`, `Rock`, `Anime`) or click the search bar to scroll through live MP3 stations worldwide with a draggable scrollbar—complete with **station logos**, **Minecraft pixel-art country flags**, full country-name hover tooltips, and `+` to pin.

![MineRadio 6 Discover Tab](assets/screenshots/discover-tab.png)

### 3. Pinned Favorites & Custom Stream URLs (`FAVORITES`)
Your pinned stations appear on their own wheel and quick list, or click **`+ URL`** to add any custom Icecast/MP3 stream.

![MineRadio 6 Favorites Tab](assets/screenshots/favorites-tab.png)

### 4. Spotify Integration (`SPOTIFY`) — Free & Premium Supported
- **Zero-Setup Desktop Mode (Works with Spotify Free & Premium):** Just open Spotify Desktop and switch to **`SPOTIFY`** — no login, no Client ID, and no Premium required! View live album cover art (hover/click the cover to play/pause), song title, artist, album name, skip tracks (`Q`/`E`), pause/resume (`X`), resync with **`↻ REFRESH`**, and control Spotify Desktop volume directly from the HUD.

![MineRadio 6 Spotify Free Desktop Mode](assets/screenshots/spotify-free-tab.jpg)

- **Optional Spotify API Mode (Playlists on the Wheel):** Connect your own Spotify Client ID in `⚙ Settings` to browse your playlists right on the top wheel, scroll through songs inside each playlist, and control shuffle & remote devices *(remote playlist playback requires Spotify Premium; Free accounts automatically fall back to local desktop controls)*.

![MineRadio 6 Spotify Playlists Tab](assets/screenshots/spotify-tab.png)

### 5. Customizable Key Binds
All shortcuts can be rebound anytime in **Options → Controls → Key Binds** under **MineRadio 6**.

![MineRadio 6 Keybinds](assets/screenshots/keybinds.png)

---

## Controls

| Key | Action |
| :--- | :--- |
| **`R`** | Open / Close MineRadio 6 HUD (supports **Toggle** or **Hold** in `⚙ Settings`) |
| **`Q` / `E`** or **Mouse Wheel** | Flip stations / playlists on the wheel |
| **`↑` / `↓`** | Switch mode (`RADIO` / `FAVORITES` / `DISCOVER` / `SPOTIFY`) |
| **`X`** | Turn radio ON / OFF |
| **`[` / `]`** | Quick-cycle stations (or next/previous Spotify track) without opening the HUD |
| **`\`** | Quick mute / resume |
| **`WASD` / `Space` / `Shift`** | Keep walking, sprinting, riding, or flying while tuning |

---

## Installation

1. Install **Fabric** (+ Fabric API), **NeoForge**, or **Forge** for your Minecraft version (`26.4.1`, `1.21.11`, `1.21.4`, `1.21.1`, `1.20.1`, or `1.8.9`).
2. Download the matching `mineradio6-<loader>-1.0.0+mc<version>.jar` from the **[Releases page](https://github.com/rafbradey/MineRadio6/releases/latest)**.
3. Drop the `.jar` file into your `.minecraft/mods` folder.
4. Launch Minecraft and press **`R`** in-game!

---

## Tutorial: Optional Spotify API Setup (Playlists on the Wheel)

> **Note:** Both **Live Radio** (`RADIO`, `FAVORITES`, `DISCOVER`) and **Spotify Desktop control** (live album art, Now Playing, Play/Pause, Next/Prev, and volume for **Spotify Free & Premium**) work out of the box with **no account or setup**. Only follow this tutorial if you also want to browse your Spotify playlists directly on the wheel *(remote playlist playback & shuffle require **Spotify Premium**, enforced by Spotify's Web API)*.

### Step 1 — Open Spotify Developer Dashboard & Click `Create app`
Go to **[developer.spotify.com/dashboard](https://developer.spotify.com/dashboard)**, log in with your Spotify account, and click **Create app**.

![Step 1 — Click Create app](assets/tutorial/step1-dashboard.png)

---

### Step 2 — Enter the Redirect URI & Save
1. Enter any **App name** (e.g. `MineRadio6`) and **App description**.
2. In **Redirect URI**, paste `http://127.0.0.1:28465/callback` and click **Add**.
3. Check the Spotify Developer Terms box and click **Save**.

![Step 2 — Enter Redirect URI and Save](assets/tutorial/step2-create-app.png)

---

### Step 3 — Copy Your Client ID
Under **Basic Information → Credentials**, click the copy icon next to your **Client ID**.
*(You do **not** need the Client Secret — MineRadio 6 uses secure local PKCE OAuth.)*

![Step 3 — Copy Client ID](assets/tutorial/step3-copy-client-id.png)

---

### Step 4 — Paste in MineRadio 6 Settings & Connect
1. In Minecraft, press **`R`** and click the **`⚙` Settings** gear in the top-right corner *(you can also click **`Get Client ID ↗`** inside Settings to open the Spotify Developer Dashboard directly)*.
2. Click the **Spotify Client ID** box and paste your Client ID *(masked as `***` by default for stream safety; use the eye icon to reveal or `×` to remove/disconnect anytime)*.
3. Click **Connect Spotify** and approve in your browser.
4. Keep **Spotify Desktop** running on your PC (you can minimize it to your Windows system tray) and switch to the **SPOTIFY** tab!

![Step 4 — Connect Spotify in Settings](assets/tutorial/step4-connect-settings.png)

---

## Need Help or Found a Bug?
Please open a ticket in the **[Issues tab](https://github.com/rafbradey/MineRadio6/issues)** with your Minecraft version, mod loader (Fabric / NeoForge / Forge), and screenshots/logs.

---

## License & Disclaimer
- **MineRadio 6 Original Code & Mod Assets:** All Rights Reserved (with Limited Permissions) — Copyright © 2026 raf5000. Personal code modification/PRs, external mod dependencies (addons linking to official downloads), and modpacks linking to official releases are permitted; reuploads, bundling/shading, and monetization/commercial use are strictly prohibited without prior written permission. See [LICENSE](LICENSE) for full terms.
- **Third-Party Library:** Bundles [JLayer 1.0.1](https://github.com/umjammer/jlayer) (LGPL-2.1) unmodified for MP3 playback.
- **Third-Party Content, Icons & Trademarks:** MineRadio 6 does **not** host, store, or claim ownership over any music, radio streams, station icons/logos, or album cover artwork. All songs, live streams, station names, third-party icons, logos, and artwork belong solely to their respective owners (Nightride FM, SomaFM, Radio Browser stations, and Spotify). Not affiliated with or endorsed by Mojang, Microsoft, Rockstar Games, or Spotify.
