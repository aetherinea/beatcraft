package com.beatcraft.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class ServerConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("BeatCraft");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("beatcraft-server.json");

    public String downloadModsUrl = "https://drive.google.com/drive/folders/REPLACE_WITH_YOUR_LINK";
    public String promptTitle = "BeatCraft Music Mod Recommended";
    public String promptMessage = "You should install these mods and put them in your mods folder for the best experience (in-game YouTube music player & 3D speakers).";
    public String downloadButtonLabel = "Download Mods (Google Drive)";
    public int checkDelayTicks = 40;
    public boolean allowGlobalControlForAll = true;
    public int maxQueueSize = 50;
    public int speakerRangeBlocks = 28;

    private static ServerConfig INSTANCE = new ServerConfig();

    public static ServerConfig get() {
        return INSTANCE;
    }

    public static void load() {
        if (Files.exists(CONFIG_PATH)) {
            try {
                String json = Files.readString(CONFIG_PATH);
                ServerConfig loaded = GSON.fromJson(json, ServerConfig.class);
                if (loaded != null) {
                    INSTANCE = loaded;
                }
            } catch (IOException e) {
                LOGGER.error("Failed to read beatcraft-server.json, using defaults", e);
            }
        }
        save();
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
