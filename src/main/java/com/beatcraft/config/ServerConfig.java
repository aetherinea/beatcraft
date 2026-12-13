package com.beatcraft.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

public class ServerConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("BeatCraft");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("beatcraft-server.json");

    private static final String DEFAULT_URL = "https://drive.google.com/drive/folders/REPLACE_WITH_YOUR_LINK";
    private static final String DEFAULT_TITLE = "BeatCraft Music Mod Recommended";
    private static final String DEFAULT_MSG = "You should install these mods and put them in your mods folder for the best experience (in-game YouTube music player & 3D speakers).";
    private static final String DEFAULT_BTN = "Download Mods (Google Drive)";

    public String downloadModsUrl = DEFAULT_URL;
    public String promptTitle = DEFAULT_TITLE;
    public String promptMessage = DEFAULT_MSG;
    public String downloadButtonLabel = DEFAULT_BTN;
    public int checkDelayTicks = 40;
    public boolean allowGlobalControlForAll = false;
    public int maxQueueSize = 50;
    public int speakerRangeBlocks = 28;

    private static volatile ServerConfig INSTANCE = new ServerConfig();

    public static ServerConfig get() {
        return INSTANCE;
    }

    public static void load() {
        boolean shouldSave = !Files.exists(CONFIG_PATH);
        if (!shouldSave) {
            try {
                String json = Files.readString(CONFIG_PATH);
                ServerConfig loaded = GSON.fromJson(json, ServerConfig.class);
                if (loaded != null) {
                    loaded.validate();
                    INSTANCE = loaded;
                    shouldSave = true;
                }
            } catch (IOException | JsonParseException e) {
                LOGGER.error("Failed to read beatcraft-server.json, using defaults", e);
            }
        }
        if (shouldSave) {
            save();
        }
    }

    private void validate() {
        if (downloadModsUrl == null || downloadModsUrl.isBlank()) {
            downloadModsUrl = DEFAULT_URL;
        } else {
            try {
                URI uri = URI.create(downloadModsUrl.trim());
                String scheme = uri.getScheme();
                if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                    downloadModsUrl = DEFAULT_URL;
                }
            } catch (IllegalArgumentException e) {
                downloadModsUrl = DEFAULT_URL;
            }
        }
        if (promptTitle == null || promptTitle.isBlank()) promptTitle = DEFAULT_TITLE;
        if (promptMessage == null || promptMessage.isBlank()) promptMessage = DEFAULT_MSG;
        if (downloadButtonLabel == null || downloadButtonLabel.isBlank()) downloadButtonLabel = DEFAULT_BTN;

        checkDelayTicks = Math.clamp(checkDelayTicks, 10, 600);
        maxQueueSize = Math.clamp(maxQueueSize, 1, 200);
        speakerRangeBlocks = Math.clamp(speakerRangeBlocks, 4, 128);
    }

    public static void save() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(INSTANCE));
        } catch (IOException e) {
            LOGGER.error("Failed to save beatcraft-server.json", e);
        }
    }
}
