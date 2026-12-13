# BeatCraft (Minecraft 26.3 Fabric)

Lightweight, animated YouTube music player mod for Fabric **26.3** (server + client), designed for phone hosted servers (ARM64) and mid/low end client PCs.

## Features
- **3 Listening Modes:** Personal queue, Global synced queue, and placeable **3D Speaker** blocks with directional OpenAL distance falloff.
- **Zero Server Audio Load:** Server only syncs track IDs & timestamps; clients stream and decode audio locally via Lavaplayer + OpenAL.
- **Smart Vanilla Join Popup:** Detects whether a joining player has BeatCraft installed. Modded players never see the popup; unmodded players get a native Minecraft Dialog screen with a clickable Google Drive download button.
- **Ad-Free Streaming:** Pulls direct audio streams from YouTube via `youtube-source`.

## How to Build with GitHub Actions (No PC Required)
1. Create a new GitHub repository and push this folder (from Termux or GitHub web/mobile).
2. Open the **Actions** tab on GitHub—the `.github/workflows/build.yml` workflow will automatically compile using **Java 25** and **Gradle 9.6.0**.
3. Download the compiled `BeatCraft-26.3-Fabric` `.jar` artifact from the finished workflow run.

## Server Setup
1. Put `beatcraft-1.0.0.jar` and **Fabric API (`0.160.5+26.3`)** in your server's `mods/` folder.
2. Start the server once to generate `config/beatcraft-server.json`.
3. Share the same `.jar` with your players—they press **`M`** or run **`/music`** in-game to open the player.
