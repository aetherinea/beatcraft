package com.beatcraft.server;

import com.beatcraft.config.ServerConfig;
import com.beatcraft.network.BeatCraftPayloads.*;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.YoutubeSourceOptions;
import dev.lavalink.youtube.clients.*;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

public final class ServerQueueManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("BeatCraft");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Path statePath = null;
    private static Path metricsPath = null;
    private static String lastMetricsSignature = "";

    private static final double MAX_SPEAKER_INTERACT_DIST_SQ = 64.0;
    private static final long SEARCH_COOLDOWN_MS = 1000L;
    private static final long CONTROL_COOLDOWN_MS = 150L;
    private static final UUID ZERO_UUID = new UUID(0L, 0L);

    private static final Set<String> ALLOWED_YT_HOSTS = Set.of(
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be"
    );

    private static volatile boolean initialized = false;
    private static ExecutorService resolverPool;
    private static AudioPlayerManager playerManager;

    private record SpeakerKey(ResourceKey<Level> dimension, BlockPos pos) {}

    private static final class QueueRoom {
        TrackInfo current = null;
        long startedEpochMs = 0L;
        long pausedPositionMs = 0L;
        boolean paused = false;
        boolean chunkPaused = false;
        boolean disconnectPaused = false;
        boolean channelPaused = false;
        LoopMode loopMode = LoopMode.OFF;
        int trackSeq = 0;
        final List<TrackInfo> queue = new ArrayList<>();
        final Set<UUID> activeListeners = new HashSet<>();

        long currentPositionMs() {
            if (current == null) return 0L;
            if (paused) return pausedPositionMs;
            return Math.max(0L, System.currentTimeMillis() - startedEpochMs);
        }

        boolean isEmptyState() {
            return current == null && queue.isEmpty();
        }
    }

    private static final class SavedState {
        Map<String, SavedRoom> personalRooms = new HashMap<>();
        List<SavedSpeaker> speakerRooms = new ArrayList<>();
        Map<String, Map<String, List<TrackInfo>>> playlists = new HashMap<>();
    }

    private static final class SavedSpeaker {
        String dimension;
        int x;
        int y;
        int z;
        SavedRoom room;
    }

    private static final class SavedRoom {
        TrackInfo current;
        long positionMs;
        boolean paused;
        boolean chunkPaused;
        boolean disconnectPaused;
        boolean channelPaused;
        int loopMode;
        boolean looping;
        List<TrackInfo> queue = new ArrayList<>();
    }

    private static final class JamSession {
        final UUID id = UUID.randomUUID();
        final UUID hostId;
        final String hostName;
        final String name;
        final Set<UUID> members = new LinkedHashSet<>();
        final Set<UUID> pendingRequests = new LinkedHashSet<>();
        final QueueRoom room = new QueueRoom();

        JamSession(UUID hostId, String hostName, String name) {
            this.hostId = hostId;
            this.hostName = hostName;
            this.name = name;
            this.members.add(hostId);
        }
    }

    private static final QueueRoom EMPTY_ROOM = new QueueRoom();
    private static final QueueRoom GLOBAL_ROOM = new QueueRoom();
    private static final Map<UUID, QueueRoom> PERSONAL_ROOMS = new HashMap<>();
    private static final Map<UUID, Map<String, List<TrackInfo>>> PLAYER_PLAYLISTS = new LinkedHashMap<>();
    private static final Map<SpeakerKey, QueueRoom> SPEAKER_ROOMS = new HashMap<>();
    private static final Map<UUID, JamSession> JAM_SESSIONS = new LinkedHashMap<>();
    private static final Map<UUID, UUID> PLAYER_JAM = new HashMap<>();
    private static final Map<UUID, PlayMode> PLAYER_ACTIVE_CHANNEL = new HashMap<>();
    private static final Set<UUID> GLOBAL_SUBSCRIBERS = new HashSet<>();
    private static final Map<UUID, Long> LAST_SEARCH_MS = new HashMap<>();
    private static final Map<UUID, Long> LAST_CONTROL_MS = new HashMap<>();
    private static final Map<String, Long> LAST_CLIENT_ERROR_MS = new HashMap<>();
    private static final List<Map<String, Object>> RECENT_CLIENT_ERRORS = new ArrayList<>();

    private ServerQueueManager() {}

    public static void init(MinecraftServer server) {
        statePath = server.getWorldPath(LevelResource.ROOT).resolve("beatcraft-state.json");
        metricsPath = server.getWorldPath(LevelResource.ROOT).resolve("beatcraft-metrics.json");
        initialized = true;
        tickCounter = 0;
        if (resolverPool == null || resolverPool.isShutdown()) {
            resolverPool = new ThreadPoolExecutor(
                2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(32),
                r -> {
                    Thread t = new Thread(r, "BeatCraft-Resolver");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
        }
        if (playerManager != null) {
            playerManager.shutdown();
        }
        playerManager = new DefaultAudioPlayerManager();
        YoutubeSourceOptions ytOptions = new YoutubeSourceOptions()
                .setAllowSearch(true)
                .setRemoteCipher("https://cipher.kikkia.dev/", "", "beatcraft");
        playerManager.registerSourceManager(new YoutubeAudioSourceManager(
                ytOptions,
                new MWeb(), new TvHtml5Simply(), new AndroidVr(), new Ios(),
                new WebEmbedded(), new Web(), new Music()
        ));
        loadState();
    }

    public static void shutdown() {
        initialized = false;
        for (QueueRoom personal : PERSONAL_ROOMS.values()) {
            if (personal.current != null && !personal.paused) {
                personal.pausedPositionMs = personal.currentPositionMs();
                personal.paused = true;
                personal.disconnectPaused = true;
            }
        }
        saveState();
        if (resolverPool != null) {
            resolverPool.shutdownNow();
            resolverPool = null;
        }
        if (playerManager != null) {
            playerManager.shutdown();
            playerManager = null;
        }
        PERSONAL_ROOMS.clear();
        PLAYER_PLAYLISTS.clear();
        SPEAKER_ROOMS.clear();
        JAM_SESSIONS.clear();
        PLAYER_JAM.clear();
        PLAYER_ACTIVE_CHANNEL.clear();
        GLOBAL_SUBSCRIBERS.clear();
        LAST_SEARCH_MS.clear();
        LAST_CONTROL_MS.clear();
        LAST_CLIENT_ERROR_MS.clear();
        RECENT_CLIENT_ERRORS.clear();
        GLOBAL_ROOM.current = null;
        GLOBAL_ROOM.queue.clear();
        GLOBAL_ROOM.paused = false;
        GLOBAL_ROOM.loopMode = LoopMode.OFF;
        GLOBAL_ROOM.channelPaused = false;
        GLOBAL_ROOM.trackSeq = 0;
        GLOBAL_ROOM.chunkPaused = false;
        GLOBAL_ROOM.disconnectPaused = false;
        GLOBAL_ROOM.startedEpochMs = 0L;
        GLOBAL_ROOM.pausedPositionMs = 0L;
        statePath = null;
        metricsPath = null;
        lastMetricsSignature = "";
    }

    private static TrackInfo normalizeTrack(TrackInfo t) {
        if (t == null || t.videoId() == null || t.videoId().isBlank()) return null;
        return new TrackInfo(t.videoId(), t.title(), t.author(), Math.max(1L, t.durationMs()));
    }

    private static SavedRoom toSavedRoom(QueueRoom room) {
        SavedRoom sr = new SavedRoom();
        sr.current = room.current;
        sr.positionMs = room.currentPositionMs();
        sr.paused = room.paused;
        sr.chunkPaused = room.chunkPaused;
        sr.disconnectPaused = room.disconnectPaused;
        sr.channelPaused = room.channelPaused;
        sr.loopMode = room.loopMode.ordinal();
        sr.looping = (room.loopMode == LoopMode.SONG);
        sr.queue = new ArrayList<>(room.queue);
        return sr;
    }

    private static QueueRoom fromSavedRoom(SavedRoom sr) {
        QueueRoom room = new QueueRoom();
        room.current = normalizeTrack(sr.current);
        room.paused = sr.paused;
        room.chunkPaused = sr.chunkPaused;
        room.disconnectPaused = sr.disconnectPaused;
        room.channelPaused = sr.channelPaused;
        int lm = sr.loopMode;
        if (lm == 0 && sr.looping) lm = LoopMode.SONG.ordinal();
        room.loopMode = LoopMode.values()[Math.clamp(lm, 0, LoopMode.values().length - 1)];
        if (sr.queue != null) {
            for (TrackInfo t : sr.queue) {
                TrackInfo norm = normalizeTrack(t);
                if (norm != null) room.queue.add(norm);
            }
        }
        long pos = Math.max(0L, sr.positionMs);
        if (room.paused) {
            room.pausedPositionMs = pos;
        } else if (room.current != null) {
            room.startedEpochMs = System.currentTimeMillis() - pos;
        }
        return room;
    }

    private static void saveState() {
        try {
            SavedState state = new SavedState();
            for (var entry : PERSONAL_ROOMS.entrySet()) {
                if (!entry.getValue().isEmptyState()) {
                    state.personalRooms.put(entry.getKey().toString(), toSavedRoom(entry.getValue()));
                }
            }
            for (var entry : SPEAKER_ROOMS.entrySet()) {
                if (!entry.getValue().isEmptyState()) {
                    SpeakerKey key = entry.getKey();
                    SavedSpeaker ss = new SavedSpeaker();
                    ss.dimension = key.dimension().identifier().toString();
                    ss.x = key.pos().getX();
                    ss.y = key.pos().getY();
                    ss.z = key.pos().getZ();
                    ss.room = toSavedRoom(entry.getValue());
                    state.speakerRooms.add(ss);
                }
            }
            for (var entry : PLAYER_PLAYLISTS.entrySet()) {
                if (!entry.getValue().isEmpty()) {
                    Map<String, List<TrackInfo>> copy = new LinkedHashMap<>();
                    for (var pl : entry.getValue().entrySet()) {
                        copy.put(pl.getKey(), new ArrayList<>(pl.getValue()));
                    }
                    state.playlists.put(entry.getKey().toString(), copy);
                }
            }
            if (statePath == null) return;
            Files.createDirectories(statePath.getParent());
            Path tmp = statePath.resolveSibling("beatcraft-state.json.tmp");
            Files.writeString(tmp, GSON.toJson(state));
            try {
                Files.move(tmp, statePath, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicEx) {
                Files.move(tmp, statePath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            writeMetrics(true);
        } catch (IOException e) {
            LOGGER.error("Failed to save beatcraft-state.json", e);
        }
    }

    private static void writeMetrics(boolean force) {
        if (metricsPath == null) return;
        try {
            int activePlaying = 0;
            int pausedCount = 0;
            List<Map<String, Object>> speakers = new ArrayList<>();
            StringBuilder sig = new StringBuilder();
            for (var entry : SPEAKER_ROOMS.entrySet()) {
                SpeakerKey key = entry.getKey();
                QueueRoom room = entry.getValue();
                boolean playing = room.current != null && !room.paused;
                if (playing) activePlaying++;
                else if (room.current != null) pausedCount++;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("dimension", key.dimension().identifier().toString());
                item.put("x", key.pos().getX());
                item.put("y", key.pos().getY());
                item.put("z", key.pos().getZ());
                item.put("playing", playing);
                item.put("videoId", room.current != null ? room.current.videoId() : "");
                item.put("title", room.current != null ? room.current.title() : "");
                item.put("listeners", room.activeListeners.size());
                speakers.add(item);
                sig.append(key.pos().asLong()).append(':').append(playing).append(':')
                   .append(room.activeListeners.size()).append(';');
            }
            String sigStr = sig.toString();
            if (!force && sigStr.equals(lastMetricsSignature)) return;
            lastMetricsSignature = sigStr;

            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("updatedAt", java.time.Instant.now().toString());
            metrics.put("totalJukeboxes", SPEAKER_ROOMS.size());
            metrics.put("activePlayingJukeboxes", activePlaying);
            metrics.put("pausedJukeboxes", pausedCount);
            metrics.put("jukeboxes", speakers);
            metrics.put("recentClientErrors", new ArrayList<>(RECENT_CLIENT_ERRORS));

            Files.createDirectories(metricsPath.getParent());
            Path tmp = metricsPath.resolveSibling("beatcraft-metrics.json.tmp");
            Files.writeString(tmp, GSON.toJson(metrics));
            try {
                Files.move(tmp, metricsPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicEx) {
                Files.move(tmp, metricsPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {}
    }

    private static void loadState() {
        PERSONAL_ROOMS.clear();
        PLAYER_PLAYLISTS.clear();
        SPEAKER_ROOMS.clear();
        if (statePath == null || !Files.exists(statePath)) return;
        try {
            String json = Files.readString(statePath);
            SavedState state = GSON.fromJson(json, SavedState.class);
            if (state == null) return;
            if (state.personalRooms != null) {
                for (var entry : state.personalRooms.entrySet()) {
                    try {
                        UUID pid = UUID.fromString(entry.getKey());
                        if (entry.getValue() != null) {
                            PERSONAL_ROOMS.put(pid, fromSavedRoom(entry.getValue()));
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
            if (state.speakerRooms != null) {
                for (SavedSpeaker ss : state.speakerRooms) {
                    if (ss == null || ss.dimension == null || ss.room == null) continue;
                    Identifier dimId = Identifier.tryParse(ss.dimension);
                    if (dimId == null) continue;
                    ResourceKey<Level> dim = ResourceKey.create(Registries.DIMENSION, dimId);
                    BlockPos pos = new BlockPos(ss.x, ss.y, ss.z);
                    SPEAKER_ROOMS.put(new SpeakerKey(dim, pos), fromSavedRoom(ss.room));
                }
            }
            if (state.playlists != null) {
                for (var entry : state.playlists.entrySet()) {
                    try {
                        UUID pid = UUID.fromString(entry.getKey());
                        if (entry.getValue() != null) {
                            Map<String, List<TrackInfo>> map = new LinkedHashMap<>();
                            for (var pl : entry.getValue().entrySet()) {
                                if (pl.getKey() != null && pl.getValue() != null) {
                                    List<TrackInfo> list = new ArrayList<>();
                                    for (TrackInfo t : pl.getValue()) {
                                        TrackInfo norm = normalizeTrack(t);
                                        if (norm != null) list.add(norm);
                                    }
                                    map.put(pl.getKey(), list);
                                }
                            }
                            if (!map.isEmpty()) PLAYER_PLAYLISTS.put(pid, map);
                        }
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Failed to load beatcraft-state.json", e);
        }
    }

    public static void onPlayerReady(ServerPlayer player, MinecraftServer server) {
        sendPlaylistList(player);
        UUID pid = player.getUUID();
        boolean globalSub = GLOBAL_SUBSCRIBERS.contains(pid);
        sendSync(player, buildPayload(PlayMode.GLOBAL, BlockPos.ZERO, globalSub, GLOBAL_ROOM), globalSub);

        QueueRoom personal = PERSONAL_ROOMS.get(pid);
        if (personal != null && !personal.isEmptyState()) {
            if (personal.disconnectPaused) {
                if (personal.current != null && !personal.channelPaused) {
                    personal.startedEpochMs = System.currentTimeMillis() - personal.pausedPositionMs;
                    personal.paused = false;
                }
                personal.disconnectPaused = false;
                saveState();
            }
            PLAYER_ACTIVE_CHANNEL.putIfAbsent(pid, PlayMode.PERSONAL);
            boolean listenPersonal = PLAYER_ACTIVE_CHANNEL.get(pid) == PlayMode.PERSONAL;
            sendSync(player, buildPayload(PlayMode.PERSONAL, BlockPos.ZERO, listenPersonal, personal), globalSub);
        }

        syncNearbySpeakersForPlayer(player, server);
    }

    public static void onPlayerChangeWorld(ServerPlayer player, MinecraftServer server) {
        UUID pid = player.getUUID();
        ResourceKey<Level> newDim = player.level().dimension();
        boolean globalSub = GLOBAL_SUBSCRIBERS.contains(pid);
        for (var entry : SPEAKER_ROOMS.entrySet()) {
            SpeakerKey key = entry.getKey();
            QueueRoom sRoom = entry.getValue();
            if (!newDim.equals(key.dimension()) && sRoom.activeListeners.remove(pid)) {
                sendSync(player, buildPayload(PlayMode.SPEAKER, key.pos(), false, EMPTY_ROOM), globalSub);
            }
        }
        syncNearbySpeakersForPlayer(player, server);
    }

    private static void syncNearbySpeakersForPlayer(ServerPlayer player, MinecraftServer server) {
        UUID pid = player.getUUID();
        double maxDistSq = Math.pow(Math.max(ServerConfig.get().speakerRangeBlocks + 2, 45), 2);
        ResourceKey<Level> playerDim = player.level().dimension();
        ServerLevel playerLevel = server.getLevel(playerDim);
        boolean globalSub = GLOBAL_SUBSCRIBERS.contains(pid);
        for (var entry : SPEAKER_ROOMS.entrySet()) {
            SpeakerKey key = entry.getKey();
            QueueRoom sRoom = entry.getValue();
            if (sRoom.current != null && !sRoom.paused && playerDim.equals(key.dimension())
                    && playerLevel != null && playerLevel.isLoaded(key.pos())) {
                BlockPos pos = key.pos();
                if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= maxDistSq) {
                    sRoom.activeListeners.add(pid);
                    sendSync(player, buildPayload(PlayMode.SPEAKER, pos, true, sRoom), globalSub);
                }
            }
        }
    }

    public static void onPlayerDisconnect(UUID playerId, MinecraftServer server) {
        QueueRoom personal = PERSONAL_ROOMS.get(playerId);
        if (personal != null && personal.current != null && !personal.paused) {
            personal.pausedPositionMs = personal.currentPositionMs();
            personal.paused = true;
            personal.disconnectPaused = true;
            saveState();
        }

        for (QueueRoom sRoom : SPEAKER_ROOMS.values()) {
            sRoom.activeListeners.remove(playerId);
        }
        if (personal != null && personal.isEmptyState()) {
            PERSONAL_ROOMS.remove(playerId);
        }
        Map<String, List<TrackInfo>> plMap = PLAYER_PLAYLISTS.get(playerId);
        if (plMap != null && plMap.isEmpty()) {
            PLAYER_PLAYLISTS.remove(playerId);
        }
        GLOBAL_SUBSCRIBERS.remove(playerId);
        PLAYER_ACTIVE_CHANNEL.remove(playerId);
        LAST_SEARCH_MS.remove(playerId);
        LAST_CONTROL_MS.remove(playerId);

        boolean jamChanged = false;
        UUID sid = PLAYER_JAM.remove(playerId);
        if (sid != null) {
            JamSession session = JAM_SESSIONS.get(sid);
            if (session != null) {
                session.members.remove(playerId);
                session.pendingRequests.remove(playerId);
                jamChanged = true;
                if (session.hostId.equals(playerId)) {
                    for (UUID m : new ArrayList<>(session.members)) {
                        PLAYER_JAM.remove(m);
                        ServerPlayer member = server.getPlayerList().getPlayer(m);
                        if (member != null) {
                            member.sendSystemMessage(Component.literal("[BeatCraft] " + session.name + " ended (host disconnected)."));
                            if (PLAYER_ACTIVE_CHANNEL.get(m) == PlayMode.JAM) {
                                PLAYER_ACTIVE_CHANNEL.put(m, PlayMode.PERSONAL);
                                QueueRoom pRoom = PERSONAL_ROOMS.getOrDefault(m, EMPTY_ROOM);
                                sendSync(member, buildPayload(PlayMode.PERSONAL, BlockPos.ZERO, true, pRoom), GLOBAL_SUBSCRIBERS.contains(m));
                            }
                        }
                    }
                    JAM_SESSIONS.remove(sid);
                }
            }
        }
        for (JamSession s : JAM_SESSIONS.values()) {
            if (s.pendingRequests.remove(playerId)) {
                jamChanged = true;
            }
        }
        if (jamChanged) {
            broadcastJamList(server);
        }
    }

    public static void onSpeakerBroken(ResourceKey<Level> dim, BlockPos pos, MinecraftServer server) {
        SpeakerKey key = new SpeakerKey(dim, pos);
        QueueRoom room = SPEAKER_ROOMS.remove(key);
        if (room != null) {
            room.current = null;
            room.queue.clear();
            room.paused = false;
            room.chunkPaused = false;
            room.pausedPositionMs = 0L;
            broadcastRoom(null, PlayMode.SPEAKER, dim, pos, room, true, server);
            saveState();
        }
    }

    public static void syncSpeakerToPlayer(ServerPlayer player, BlockPos pos) {
        QueueRoom room = SPEAKER_ROOMS.getOrDefault(new SpeakerKey(player.level().dimension(), pos), EMPTY_ROOM);
        sendSync(player, buildPayload(PlayMode.SPEAKER, pos, false, room), GLOBAL_SUBSCRIBERS.contains(player.getUUID()));
    }

    private static String sanitizeLogField(String s, int maxLen) {
        if (s == null) return "";
        String cleaned = s.replaceAll("[\\r\\n\\t\\p{Cntrl}]+", " ").trim();
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }

    public static void registerNetworking() {
        ServerPlayNetworking.registerGlobalReceiver(ClientErrorReportPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    ServerPlayer player = context.player();
                    if (!ModCheckHandler.isModded(player.getUUID())) return;
                    String vid = sanitizeLogField(payload.videoId(), 32);
                    String srcKey = sanitizeLogField(payload.sourceKey(), 96);
                    String err = sanitizeLogField(payload.errorSummary(), 512);
                    if (err.isEmpty()) return;

                    long now = System.currentTimeMillis();
                    String dedupeKey = player.getUUID() + "|" + vid + "|" + err;
                    Long prev = LAST_CLIENT_ERROR_MS.get(dedupeKey);
                    if (prev != null && now - prev < 30_000L) return;
                    if (LAST_CLIENT_ERROR_MS.size() > 512) LAST_CLIENT_ERROR_MS.clear();
                    LAST_CLIENT_ERROR_MS.put(dedupeKey, now);

                    String playerName = player.getName().getString();
                    LOGGER.warn("[BeatCraft-ClientError] player={} source={} videoId={} error={}",
                            playerName, srcKey, vid, err);

                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("time", java.time.Instant.now().toString());
                    entry.put("player", playerName);
                    entry.put("source", srcKey);
                    entry.put("videoId", vid);
                    entry.put("error", err);
                    RECENT_CLIENT_ERRORS.add(entry);
                    while (RECENT_CLIENT_ERRORS.size() > 30) {
                        RECENT_CLIENT_ERRORS.remove(0);
                    }
                    writeMetrics(true);
                })
        );
        ServerPlayNetworking.registerGlobalReceiver(SearchRequestPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    ServerPlayer player = context.player();
                    int modeIdx = payload.modeOrdinal();
                    if (modeIdx < 0 || modeIdx >= PlayMode.values().length) return;
                    PlayMode mode = PlayMode.values()[modeIdx];

                    if (mode == PlayMode.GLOBAL && !canControlGlobal(player)) return;
                    if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, payload.speakerPos())) return;
                    if (mode == PlayMode.JAM && !PLAYER_JAM.containsKey(player.getUUID())) return;

                    long now = System.currentTimeMillis();
                    if (!payload.enqueue()) {
                        Long prev = LAST_SEARCH_MS.get(player.getUUID());
                        if (prev != null && now - prev < SEARCH_COOLDOWN_MS) return;
                        LAST_SEARCH_MS.put(player.getUUID(), now);
                    } else {
                        Long prev = LAST_CONTROL_MS.get(player.getUUID());
                        if (prev != null && now - prev < CONTROL_COOLDOWN_MS) return;
                        LAST_CONTROL_MS.put(player.getUUID(), now);
                    }

                    String raw = payload.query().trim();
                    if (raw.isEmpty() || raw.length() > 256) return;

                    String identifier = sanitizeIdentifier(raw);
                    if (identifier == null) {
                        ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                        return;
                    }

                    ResourceKey<Level> dim = player.level().dimension();
                    BlockPos speakerPos = payload.speakerPos();

                    final AudioPlayerManager pm = playerManager;
                    final ExecutorService pool = resolverPool;
                    if (!initialized || pm == null || pool == null || pool.isShutdown()) return;

                    try {
                        pool.submit(() -> pm.loadItem(identifier, new AudioLoadResultHandler() {
                            @Override
                            public void trackLoaded(AudioTrack track) {
                                TrackInfo info = toInfo(track);
                                context.server().execute(() -> {
                                    if (!initialized || player.hasDisconnected()) return;
                                    if (payload.enqueue()) {
                                        if (mode == PlayMode.SPEAKER && !player.level().dimension().equals(dim)) return;
                                        enqueue(player, mode, dim, speakerPos, info, payload.playNow(), context.server());
                                    } else {
                                        ServerPlayNetworking.send(player, new SearchResultsPayload(List.of(info)));
                                    }
                                });
                            }

                            @Override
                            public void playlistLoaded(AudioPlaylist playlist) {
                                List<TrackInfo> list = playlist.getTracks().stream().limit(8).map(ServerQueueManager::toInfo).toList();
                                context.server().execute(() -> {
                                    if (!initialized || player.hasDisconnected()) return;
                                    if (payload.enqueue() && !list.isEmpty()) {
                                        if (mode == PlayMode.SPEAKER && !player.level().dimension().equals(dim)) return;
                                        enqueue(player, mode, dim, speakerPos, list.get(0), payload.playNow(), context.server());
                                    } else {
                                        ServerPlayNetworking.send(player, new SearchResultsPayload(list));
                                    }
                                });
                            }

                            @Override
                            public void noMatches() {
                                context.server().execute(() -> {
                                    if (initialized && !player.hasDisconnected()) ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                                });
                            }

                            @Override
                            public void loadFailed(FriendlyException exception) {
                                context.server().execute(() -> {
                                    if (initialized && !player.hasDisconnected()) ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                                });
                            }
                        }));
                    } catch (RejectedExecutionException ignored) {
                        ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                    }
                })
        );

        ServerPlayNetworking.registerGlobalReceiver(ControlActionPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    ServerPlayer player = context.player();
                    int modeIdx = payload.modeOrdinal();
                    int actIdx = payload.actionOrdinal();
                    if (modeIdx < 0 || modeIdx >= PlayMode.values().length) return;
                    if (actIdx < 0 || actIdx >= ControlAction.values().length) return;

                    long now = System.currentTimeMillis();
                    Long prev = LAST_CONTROL_MS.get(player.getUUID());
                    if (prev != null && now - prev < CONTROL_COOLDOWN_MS) return;
                    LAST_CONTROL_MS.put(player.getUUID(), now);

                    PlayMode mode = PlayMode.values()[modeIdx];
                    ControlAction action = ControlAction.values()[actIdx];
                    handleControl(player, mode, player.level().dimension(), payload.speakerPos(), action, payload.indexArg(), context.server());
                })
        );

        ServerPlayNetworking.registerGlobalReceiver(JamActionPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    int idx = payload.actionOrdinal();
                    if (idx < 0 || idx >= JamAction.values().length) return;
                    handleJamAction(context.player(), JamAction.values()[idx], payload.targetId(), payload.textArg(), context.server());
                })
        );

        ServerPlayNetworking.registerGlobalReceiver(PlaylistActionPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    int actIdx = payload.actionOrdinal();
                    int modeIdx = payload.targetModeOrdinal();
                    if (actIdx < 0 || actIdx >= PlaylistAction.values().length) return;
                    if (modeIdx < 0 || modeIdx >= PlayMode.values().length) return;
                    handlePlaylistAction(
                            context.player(),
                            PlaylistAction.values()[actIdx],
                            PlayMode.values()[modeIdx],
                            context.player().level().dimension(),
                            payload.speakerPos(),
                            payload.playlistName(),
                            payload.indexArg(),
                            payload.track(),
                            context.server()
                    );
                })
        );
    }

    private static void handleJamAction(ServerPlayer player, JamAction action, UUID targetId, String textArg, MinecraftServer server) {
        UUID pid = player.getUUID();
        switch (action) {
            case REQUEST_LIST -> sendJamState(player, server);
            case CREATE -> {
                leaveCurrentJam(player, server);
                String name = (textArg != null && !textArg.isBlank())
                        ? textArg.trim()
                        : player.getName().getString() + "'s Jam";
                JamSession session = new JamSession(pid, player.getName().getString(), name);
                JAM_SESSIONS.put(session.id, session);
                PLAYER_JAM.put(pid, session.id);
                pausePersonalIfSwitchingAway(pid);
                PLAYER_ACTIVE_CHANNEL.put(pid, PlayMode.JAM);
                GLOBAL_SUBSCRIBERS.remove(pid);
                broadcastJamList(server);
                sendSync(player, buildPayload(PlayMode.JAM, BlockPos.ZERO, true, session.room), false);
            }
            case LEAVE -> {
                leaveCurrentJam(player, server);
                if (PLAYER_ACTIVE_CHANNEL.get(pid) == PlayMode.JAM) {
                    PLAYER_ACTIVE_CHANNEL.put(pid, PlayMode.PERSONAL);
                    QueueRoom pRoom = PERSONAL_ROOMS.computeIfAbsent(pid, k -> new QueueRoom());
                    resumePersonalIfReturning(pid, pRoom);
                    sendSync(player, buildPayload(PlayMode.PERSONAL, BlockPos.ZERO, true, pRoom), false);
                }
                broadcastJamList(server);
            }
            case REQUEST_JOIN -> {
                JamSession target = JAM_SESSIONS.get(targetId);
                if (target == null || target.members.contains(pid)) return;
                if (target.pendingRequests.size() >= 64) return;
                target.pendingRequests.add(pid);
                ServerPlayer host = server.getPlayerList().getPlayer(target.hostId);
                if (host != null) {
                    host.sendSystemMessage(Component.literal("[BeatCraft] " + player.getName().getString()
                            + " wants to join your Jam Session! Open BeatCraft (M) -> Jam tab to Accept or Deny."));
                    sendJamState(host, server);
                }
                sendJamState(player, server);
            }
            case ACCEPT_REQUEST -> {
                UUID sid = PLAYER_JAM.get(pid);
                if (sid == null) return;
                JamSession session = JAM_SESSIONS.get(sid);
                if (session == null || !session.hostId.equals(pid)) return;
                if (!session.pendingRequests.remove(targetId)) return;

                ServerPlayer joiner = server.getPlayerList().getPlayer(targetId);
                if (joiner != null) {
                    leaveCurrentJam(joiner, server);
                    session.members.add(targetId);
                    PLAYER_JAM.put(targetId, session.id);
                    pausePersonalIfSwitchingAway(targetId);
                    PLAYER_ACTIVE_CHANNEL.put(targetId, PlayMode.JAM);
                    GLOBAL_SUBSCRIBERS.remove(targetId);
                    joiner.sendSystemMessage(Component.literal("[BeatCraft] You joined " + session.name + "!"));
                    sendSync(joiner, buildPayload(PlayMode.JAM, BlockPos.ZERO, true, session.room), false);
                }
                broadcastJamList(server);
            }
            case DENY_REQUEST -> {
                UUID sid = PLAYER_JAM.get(pid);
                if (sid == null) return;
                JamSession session = JAM_SESSIONS.get(sid);
                if (session == null || !session.hostId.equals(pid)) return;
                if (session.pendingRequests.remove(targetId)) {
                    ServerPlayer req = server.getPlayerList().getPlayer(targetId);
                    if (req != null) {
                        req.sendSystemMessage(Component.literal("[BeatCraft] Your request to join " + session.name + " was declined."));
                    }
                    sendJamState(player, server);
                }
            }
        }
    }

    private static void leaveCurrentJam(ServerPlayer player, MinecraftServer server) {
        UUID pid = player.getUUID();
        UUID sid = PLAYER_JAM.remove(pid);
        if (sid == null) return;
        JamSession session = JAM_SESSIONS.get(sid);
        if (session == null) return;

        session.members.remove(pid);
        if (session.hostId.equals(pid)) {
            for (UUID memberId : new ArrayList<>(session.members)) {
                PLAYER_JAM.remove(memberId);
                ServerPlayer member = server.getPlayerList().getPlayer(memberId);
                if (member != null) {
                    member.sendSystemMessage(Component.literal("[BeatCraft] " + session.name + " was disbanded by the host."));
                    if (PLAYER_ACTIVE_CHANNEL.get(memberId) == PlayMode.JAM) {
                        PLAYER_ACTIVE_CHANNEL.put(memberId, PlayMode.PERSONAL);
                        QueueRoom pRoom = PERSONAL_ROOMS.computeIfAbsent(memberId, k -> new QueueRoom());
                        sendSync(member, buildPayload(PlayMode.PERSONAL, BlockPos.ZERO, true, pRoom), false);
                    }
                }
            }
            JAM_SESSIONS.remove(sid);
        }
    }

    private static void broadcastJamList(MinecraftServer server) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (ModCheckHandler.isModded(p.getUUID())) {
                sendJamState(p, server);
            }
        }
    }

    private static void sendJamState(ServerPlayer player, MinecraftServer server) {
        if (player.hasDisconnected()) return;
        UUID pid = player.getUUID();
        UUID sid = PLAYER_JAM.get(pid);
        JamSession mine = sid != null ? JAM_SESSIONS.get(sid) : null;

        boolean inSession = mine != null;
        boolean isHost = mine != null && mine.hostId.equals(pid);
        List<JamMemberInfo> members = new ArrayList<>();
        List<JamMemberInfo> pending = new ArrayList<>();
        if (mine != null) {
            for (UUID m : mine.members) {
                ServerPlayer mp = server.getPlayerList().getPlayer(m);
                members.add(new JamMemberInfo(m, mp != null ? mp.getName().getString() : "Player"));
            }
            if (isHost) {
                for (UUID r : mine.pendingRequests) {
                    ServerPlayer rp = server.getPlayerList().getPlayer(r);
                    if (rp != null) pending.add(new JamMemberInfo(r, rp.getName().getString()));
                }
            }
        }

        List<JamSessionSummary> avail = new ArrayList<>();
        for (JamSession s : JAM_SESSIONS.values()) {
            avail.add(new JamSessionSummary(s.id, s.name, s.hostName, s.members.size(), s.pendingRequests.contains(pid)));
        }

        ServerPlayNetworking.send(player, new JamStatePayload(
                inSession,
                isHost,
                mine != null ? mine.id : ZERO_UUID,
                mine != null ? mine.name : "",
                mine != null ? mine.hostName : "",
                members,
                pending,
                avail
        ));
    }

    private static String sanitizeIdentifier(String raw) {
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            try {
                URI uri = URI.create(raw);
                String host = uri.getHost();
                if (host == null || !ALLOWED_YT_HOSTS.contains(host.toLowerCase(Locale.ROOT))) return null;
                if (uri.getUserInfo() != null || uri.getPort() != -1) return null;
                return raw;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return "ytsearch:" + raw;
    }

    private static boolean canControlGlobal(ServerPlayer player) {
        return ServerConfig.get().allowGlobalControlForAll
                || player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    private static boolean isValidSpeakerInteraction(ServerPlayer player, BlockPos pos) {
        Level level = player.level();
        if (!level.isLoaded(pos)) return false;
        if (!level.getBlockState(pos).is(Blocks.JUKEBOX)) return false;
        return player.distanceToSqr(Vec3.atCenterOf(pos)) <= MAX_SPEAKER_INTERACT_DIST_SQ;
    }

    private static String safeTrunc(String val, int max) {
        if (val == null) return "";
        return val.length() <= max ? val : val.substring(0, max);
    }

    private static TrackInfo toInfo(AudioTrack t) {
        return new TrackInfo(
                safeTrunc(t.getIdentifier(), 64),
                safeTrunc(t.getInfo().title, 256),
                safeTrunc(t.getInfo().author, 128),
                Math.max(1L, t.getDuration())
        );
    }

    private static QueueRoom getRoom(UUID playerId, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos) {
        return switch (mode) {
            case PERSONAL -> PERSONAL_ROOMS.computeIfAbsent(playerId, k -> new QueueRoom());
            case GLOBAL -> GLOBAL_ROOM;
            case JAM -> {
                UUID sid = PLAYER_JAM.get(playerId);
                JamSession s = sid != null ? JAM_SESSIONS.get(sid) : null;
                yield s != null ? s.room : null;
            }
            case SPEAKER -> SPEAKER_ROOMS.computeIfAbsent(new SpeakerKey(dim, speakerPos), k -> new QueueRoom());
        };
    }

    private static void pausePersonalIfSwitchingAway(UUID pid) {
        if (PLAYER_ACTIVE_CHANNEL.getOrDefault(pid, PlayMode.PERSONAL) == PlayMode.PERSONAL) {
            QueueRoom pRoom = PERSONAL_ROOMS.get(pid);
            if (pRoom != null && pRoom.current != null && !pRoom.paused) {
                pRoom.pausedPositionMs = pRoom.currentPositionMs();
                pRoom.paused = true;
                pRoom.channelPaused = true;
            }
        }
    }

    private static void resumePersonalIfReturning(UUID pid, QueueRoom pRoom) {
        if (pRoom != null && pRoom.channelPaused) {
            if (pRoom.current != null) {
                pRoom.startedEpochMs = System.currentTimeMillis() - pRoom.pausedPositionMs;
                pRoom.paused = false;
            }
            pRoom.channelPaused = false;
        }
    }

    private static void enqueue(ServerPlayer player, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos, TrackInfo track, boolean playNow, MinecraftServer server) {
        if (mode == PlayMode.GLOBAL && !canControlGlobal(player)) return;
        if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, speakerPos)) return;

        QueueRoom room = getRoom(player.getUUID(), mode, dim, speakerPos);
        if (room == null) return;

        boolean startedPlayback = false;
        if (playNow || room.current == null) {
            if (room.loopMode == LoopMode.QUEUE && room.current != null && room.queue.size() < ServerConfig.get().maxQueueSize) {
                room.queue.add(room.current);
            }
            room.current = track;
            room.startedEpochMs = System.currentTimeMillis();
            room.paused = false;
            room.chunkPaused = false;
            room.disconnectPaused = false;
            room.channelPaused = false;
            room.pausedPositionMs = 0L;
            room.trackSeq++;
            startedPlayback = true;
        } else if (room.queue.size() < ServerConfig.get().maxQueueSize) {
            room.queue.add(track);
        } else {
            player.sendSystemMessage(Component.literal("[BeatCraft] Queue is full (" + ServerConfig.get().maxQueueSize + " max)."));
        }

        if (mode == PlayMode.PERSONAL) {
            if (startedPlayback) {
                PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.PERSONAL);
                GLOBAL_SUBSCRIBERS.remove(player.getUUID());
            }
            saveState();
        } else if (mode == PlayMode.GLOBAL) {
            if (startedPlayback) {
                pausePersonalIfSwitchingAway(player.getUUID());
                PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.GLOBAL);
                GLOBAL_SUBSCRIBERS.add(player.getUUID());
            }
        } else if (mode == PlayMode.JAM) {
            if (startedPlayback) {
                pausePersonalIfSwitchingAway(player.getUUID());
                PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.JAM);
                GLOBAL_SUBSCRIBERS.remove(player.getUUID());
            }
        } else if (mode == PlayMode.SPEAKER) {
            saveState();
        }

        boolean forPlayback = (mode == PlayMode.SPEAKER && startedPlayback) || startedPlayback
                || PLAYER_ACTIVE_CHANNEL.getOrDefault(player.getUUID(), PlayMode.PERSONAL) == mode;
        broadcastRoom(player, mode, dim, speakerPos, room, forPlayback, server);
    }

    private static void handleControl(ServerPlayer player, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos, ControlAction action, int idx, MinecraftServer server) {
        if (action == ControlAction.REQUEST_SYNC) {
            if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, speakerPos)) return;
            QueueRoom room = (mode == PlayMode.SPEAKER)
                    ? SPEAKER_ROOMS.getOrDefault(new SpeakerKey(dim, speakerPos), EMPTY_ROOM)
                    : getRoom(player.getUUID(), mode, dim, speakerPos);
            if (room != null) {
                sendSync(player, buildPayload(mode, speakerPos, false, room), GLOBAL_SUBSCRIBERS.contains(player.getUUID()));
            }
            return;
        }

        if (mode == PlayMode.GLOBAL && !canControlGlobal(player)) {
            if (action != ControlAction.JOIN_GLOBAL && action != ControlAction.LEAVE_GLOBAL) return;
        }
        if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, speakerPos)) return;

        QueueRoom room = (mode == PlayMode.SPEAKER)
                ? SPEAKER_ROOMS.get(new SpeakerKey(dim, speakerPos))
                : getRoom(player.getUUID(), mode, dim, speakerPos);
        if (room == null) return;

        switch (action) {
            case PLAY_PAUSE -> {
                if (room.current == null) return;
                if (room.paused) {
                    room.startedEpochMs = System.currentTimeMillis() - room.pausedPositionMs;
                    room.paused = false;
                } else {
                    room.pausedPositionMs = room.currentPositionMs();
                    room.paused = true;
                }
                room.chunkPaused = false;
                room.disconnectPaused = false;
                room.channelPaused = false;
            }
            case SKIP -> advanceRoom(room, true);
            case LOOP -> room.loopMode = LoopMode.values()[(room.loopMode.ordinal() + 1) % LoopMode.values().length];
            case SHUFFLE -> {
                if (room.queue.size() <= 1) return;
                Collections.shuffle(room.queue);
            }
            case CLEAR -> {
                room.queue.clear();
                room.current = null;
                room.paused = false;
                room.chunkPaused = false;
                room.disconnectPaused = false;
                room.channelPaused = false;
                room.startedEpochMs = 0L;
                room.pausedPositionMs = 0L;
                room.trackSeq++;
            }
            case REMOVE_AT -> {
                if (idx < 0 || idx >= room.queue.size()) return;
                room.queue.remove(idx);
            }
            case MOVE_TOP -> {
                if (idx <= 0 || idx >= room.queue.size()) return;
                TrackInfo t = room.queue.remove(idx);
                room.queue.add(0, t);
            }
            case PLAY_AT -> {
                if (idx < 0 || idx >= room.queue.size()) return;
                TrackInfo next = room.queue.remove(idx);
                if (room.loopMode == LoopMode.QUEUE && room.current != null && room.queue.size() < ServerConfig.get().maxQueueSize) {
                    room.queue.add(room.current);
                }
                room.current = next;
                room.startedEpochMs = System.currentTimeMillis();
                room.pausedPositionMs = 0L;
                room.paused = false;
                room.chunkPaused = false;
                room.disconnectPaused = false;
                room.channelPaused = false;
                room.trackSeq++;
                if (mode == PlayMode.PERSONAL) {
                    PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.PERSONAL);
                    GLOBAL_SUBSCRIBERS.remove(player.getUUID());
                } else if (mode == PlayMode.GLOBAL) {
                    pausePersonalIfSwitchingAway(player.getUUID());
                    PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.GLOBAL);
                    GLOBAL_SUBSCRIBERS.add(player.getUUID());
                } else if (mode == PlayMode.JAM) {
                    pausePersonalIfSwitchingAway(player.getUUID());
                    PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.JAM);
                    GLOBAL_SUBSCRIBERS.remove(player.getUUID());
                }
            }
            case JOIN_GLOBAL -> {
                pausePersonalIfSwitchingAway(player.getUUID());
                GLOBAL_SUBSCRIBERS.add(player.getUUID());
                PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.GLOBAL);
                sendSync(player, buildPayload(PlayMode.GLOBAL, BlockPos.ZERO, true, GLOBAL_ROOM), true);
                return;
            }
            case LEAVE_GLOBAL -> {
                GLOBAL_SUBSCRIBERS.remove(player.getUUID());
                UUID sid = PLAYER_JAM.get(player.getUUID());
                JamSession js = sid != null ? JAM_SESSIONS.get(sid) : null;
                if (js != null) {
                    PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.JAM);
                    sendSync(player, buildPayload(PlayMode.JAM, BlockPos.ZERO, true, js.room), false);
                } else {
                    PLAYER_ACTIVE_CHANNEL.put(player.getUUID(), PlayMode.PERSONAL);
                    QueueRoom pRoom = PERSONAL_ROOMS.computeIfAbsent(player.getUUID(), k -> new QueueRoom());
                    resumePersonalIfReturning(player.getUUID(), pRoom);
                    sendSync(player, buildPayload(PlayMode.PERSONAL, BlockPos.ZERO, true, pRoom), false);
                }
                return;
            }
        }
        if (mode == PlayMode.PERSONAL || mode == PlayMode.SPEAKER) {
            saveState();
        }
        boolean forPlayback = (action == ControlAction.PLAY_PAUSE || action == ControlAction.SKIP
                || action == ControlAction.CLEAR || action == ControlAction.PLAY_AT);
        broadcastRoom(player, mode, dim, speakerPos, room, forPlayback, server);
    }

    private static void advanceRoom(QueueRoom room, boolean manualSkip) {
        room.chunkPaused = false;
        room.disconnectPaused = false;
        room.channelPaused = false;
        if (!manualSkip && room.loopMode == LoopMode.SONG && room.current != null) {
            room.startedEpochMs = System.currentTimeMillis();
            room.pausedPositionMs = 0L;
            room.paused = false;
            room.trackSeq++;
            return;
        }
        if (room.loopMode == LoopMode.QUEUE && room.current != null && room.queue.size() < ServerConfig.get().maxQueueSize) {
            room.queue.add(room.current);
        }
        if (!room.queue.isEmpty()) {
            room.current = room.queue.remove(0);
            room.startedEpochMs = System.currentTimeMillis();
            room.pausedPositionMs = 0L;
            room.paused = false;
        } else {
            room.current = null;
            room.paused = false;
            room.startedEpochMs = 0L;
            room.pausedPositionMs = 0L;
        }
        room.trackSeq++;
    }

    private static int tickCounter = 0;

    public static void tick(MinecraftServer server) {
        tickCounter++;
        boolean stateDirty = false;

        checkAdvance(GLOBAL_ROOM, PlayMode.GLOBAL, Level.OVERWORLD, BlockPos.ZERO, null, server);
        for (var entry : PERSONAL_ROOMS.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
            if (p != null && PLAYER_ACTIVE_CHANNEL.getOrDefault(entry.getKey(), PlayMode.PERSONAL) == PlayMode.PERSONAL) {
                if (checkAdvance(entry.getValue(), PlayMode.PERSONAL, p.level().dimension(), BlockPos.ZERO, p, server)) {
                    stateDirty = true;
                }
            }
        }
        for (JamSession s : JAM_SESSIONS.values()) {
            ServerPlayer host = server.getPlayerList().getPlayer(s.hostId);
            checkAdvance(s.room, PlayMode.JAM, Level.OVERWORLD, BlockPos.ZERO, host, server);
        }

        double speakerRangeSq = Math.pow(Math.max(ServerConfig.get().speakerRangeBlocks + 2, 45), 2);
        var it = SPEAKER_ROOMS.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            SpeakerKey key = entry.getKey();
            QueueRoom room = entry.getValue();
            ServerLevel lvl = server.getLevel(key.dimension());

            if (lvl == null || !lvl.isLoaded(key.pos())) {
                if (room.current != null && !room.paused) {
                    room.pausedPositionMs = room.currentPositionMs();
                    room.paused = true;
                    room.chunkPaused = true;
                    stateDirty = true;
                    broadcastRoom(null, PlayMode.SPEAKER, key.dimension(), key.pos(), room, true, server);
                }
                continue;
            }

            if (!lvl.getBlockState(key.pos()).is(Blocks.JUKEBOX)) {
                room.current = null;
                room.queue.clear();
                room.paused = false;
                room.chunkPaused = false;
                room.pausedPositionMs = 0L;
                room.trackSeq++;
                broadcastRoom(null, PlayMode.SPEAKER, key.dimension(), key.pos(), room, true, server);
                room.activeListeners.clear();
                it.remove();
                stateDirty = true;
                continue;
            }

            if (room.chunkPaused) {
                if (room.current != null) {
                    room.startedEpochMs = System.currentTimeMillis() - room.pausedPositionMs;
                    room.paused = false;
                }
                room.chunkPaused = false;
                stateDirty = true;
                broadcastRoom(null, PlayMode.SPEAKER, key.dimension(), key.pos(), room, true, server);
            }

            if (checkAdvance(room, PlayMode.SPEAKER, key.dimension(), key.pos(), null, server)) {
                stateDirty = true;
            }

            if (tickCounter % 10 == 0) {
                BlockPos pos = key.pos();
                Set<UUID> nowInRange = new HashSet<>();
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (ModCheckHandler.isModded(p.getUUID())
                            && p.level().dimension().equals(key.dimension())
                            && p.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= speakerRangeSq) {
                        nowInRange.add(p.getUUID());
                        if (room.activeListeners.add(p.getUUID()) && room.current != null && !room.paused) {
                            sendSync(p, buildPayload(PlayMode.SPEAKER, pos, true, room), GLOBAL_SUBSCRIBERS.contains(p.getUUID()));
                        }
                    }
                }
                var lit = room.activeListeners.iterator();
                while (lit.hasNext()) {
                    UUID oldId = lit.next();
                    if (!nowInRange.contains(oldId)) {
                        lit.remove();
                        ServerPlayer leftP = server.getPlayerList().getPlayer(oldId);
                        if (leftP != null && ModCheckHandler.isModded(oldId)) {
                            sendSync(leftP, buildPayload(PlayMode.SPEAKER, pos, false, EMPTY_ROOM), GLOBAL_SUBSCRIBERS.contains(oldId));
                        }
                    }
                }
            }

            if (tickCounter % 40 == 0 && room.current != null && !room.paused) {
                broadcastRoom(null, PlayMode.SPEAKER, key.dimension(), key.pos(), room, true, server);
            }
        }

        if (tickCounter % 100 == 0) {
            writeMetrics(false);
        }
        if (stateDirty) {
            saveState();
        }
    }

    private static boolean checkAdvance(QueueRoom room, PlayMode mode, ResourceKey<Level> dim, BlockPos pos, ServerPlayer owner, MinecraftServer server) {
        if (room.current != null && !room.paused && room.currentPositionMs() >= Math.max(1L, room.current.durationMs())) {
            advanceRoom(room, false);
            broadcastRoom(owner, mode, dim, pos, room, true, server);
            return true;
        }
        return false;
    }

    private static SyncStatePayload buildPayload(PlayMode mode, BlockPos speakerPos, boolean forPlayback, QueueRoom room) {
        return new SyncStatePayload(
                mode.ordinal(),
                speakerPos,
                forPlayback,
                room.current != null,
                room.current != null ? room.current : new TrackInfo("", "", "", 0L),
                room.currentPositionMs(),
                System.currentTimeMillis(),
                room.paused,
                room.loopMode.ordinal(),
                room.trackSeq,
                false,
                List.copyOf(room.queue)
        );
    }

    private static void broadcastRoom(ServerPlayer actor, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos, QueueRoom room, boolean forPlayback, MinecraftServer server) {
        SyncStatePayload base = buildPayload(mode, speakerPos, forPlayback, room);

        if (mode == PlayMode.PERSONAL && actor != null) {
            boolean listen = PLAYER_ACTIVE_CHANNEL.getOrDefault(actor.getUUID(), PlayMode.PERSONAL) == PlayMode.PERSONAL;
            sendSync(actor, withPlayback(base, listen), GLOBAL_SUBSCRIBERS.contains(actor.getUUID()));
        } else if (mode == PlayMode.GLOBAL) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (ModCheckHandler.isModded(p.getUUID())) {
                    boolean sub = GLOBAL_SUBSCRIBERS.contains(p.getUUID());
                    sendSync(p, withPlayback(base, sub), sub);
                }
            }
        } else if (mode == PlayMode.JAM) {
            UUID sid = actor != null ? PLAYER_JAM.get(actor.getUUID()) : null;
            JamSession session = null;
            if (sid != null) {
                session = JAM_SESSIONS.get(sid);
            } else {
                for (JamSession s : JAM_SESSIONS.values()) {
                    if (s.room == room) { session = s; break; }
                }
            }
            if (session != null) {
                for (UUID memberId : session.members) {
                    ServerPlayer mp = server.getPlayerList().getPlayer(memberId);
                    if (mp != null && ModCheckHandler.isModded(memberId)) {
                        boolean jamActive = PLAYER_ACTIVE_CHANNEL.getOrDefault(memberId, PlayMode.PERSONAL) == PlayMode.JAM;
                        sendSync(mp, withPlayback(base, jamActive && forPlayback), GLOBAL_SUBSCRIBERS.contains(memberId));
                    }
                }
            }
        } else if (mode == PlayMode.SPEAKER) {
            int baseRadius = Math.max(ServerConfig.get().speakerRangeBlocks + 2, 45);
            double maxDistSq = Math.pow((room.current != null) ? baseRadius : baseRadius + 8, 2);
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (ModCheckHandler.isModded(p.getUUID())
                        && p.level().dimension().equals(dim)
                        && p.distanceToSqr(speakerPos.getX() + 0.5, speakerPos.getY() + 0.5, speakerPos.getZ() + 0.5) <= maxDistSq) {
                    sendSync(p, base, GLOBAL_SUBSCRIBERS.contains(p.getUUID()));
                }
            }
        }
    }

    private static SyncStatePayload withPlayback(SyncStatePayload s, boolean forPlayback) {
        return new SyncStatePayload(
                s.modeOrdinal(), s.speakerPos(), forPlayback, s.hasTrack(), s.currentTrack(),
                s.positionMs(), s.serverEpochMs(), s.paused(), s.loopModeOrdinal(), s.trackSeq(), s.globalSubscribed(), s.queue()
        );
    }

    private static void sendSync(ServerPlayer player, SyncStatePayload s, boolean globalSub) {
        if (player.hasDisconnected()) return;
        ServerPlayNetworking.send(player, new SyncStatePayload(
                s.modeOrdinal(), s.speakerPos(), s.forPlayback(), s.hasTrack(), s.currentTrack(),
                s.positionMs(), s.serverEpochMs(), s.paused(), s.loopModeOrdinal(), s.trackSeq(), globalSub, s.queue()
        ));
    }

    private static void handlePlaylistAction(ServerPlayer player, PlaylistAction action, PlayMode mode,
                                             ResourceKey<Level> dim, BlockPos speakerPos, String rawName,
                                             int indexArg, TrackInfo track, MinecraftServer server) {
        UUID pid = player.getUUID();
        Map<String, List<TrackInfo>> mine = (action == PlaylistAction.CREATE_EMPTY || action == PlaylistAction.SAVE_CURRENT || action == PlaylistAction.ADD_TRACK)
                ? PLAYER_PLAYLISTS.computeIfAbsent(pid, k -> new LinkedHashMap<>())
                : PLAYER_PLAYLISTS.getOrDefault(pid, Collections.emptyMap());
        String name = rawName != null ? rawName.trim() : "";
        if (name.length() > 48) name = name.substring(0, 48);

        switch (action) {
            case REQUEST_LIST -> sendPlaylistList(player);
            case REQUEST_DETAIL -> {
                List<TrackInfo> tracks = mine.get(name);
                if (tracks != null) {
                    sendPlaylistDetail(player, name, tracks);
                }
            }
            case CREATE_EMPTY -> {
                if (mine.size() >= 32 && !mine.containsKey(name)) {
                    player.sendSystemMessage(Component.literal("[BeatCraft] Max 32 playlists reached."));
                    return;
                }
                if (name.isEmpty()) {
                    int n = mine.size() + 1;
                    while (mine.containsKey("Playlist " + n)) n++;
                    name = "Playlist " + n;
                }
                List<TrackInfo> tracks = mine.computeIfAbsent(name, k -> new ArrayList<>());
                saveState();
                sendPlaylistList(player);
                sendPlaylistDetail(player, name, tracks);
            }
            case SAVE_CURRENT -> {
                if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, speakerPos)) return;
                QueueRoom source = (mode == PlayMode.SPEAKER)
                        ? SPEAKER_ROOMS.get(new SpeakerKey(dim, speakerPos))
                        : getRoom(pid, mode, dim, speakerPos);
                if (source == null || (source.current == null && source.queue.isEmpty())) {
                    player.sendSystemMessage(Component.literal("[BeatCraft] Queue is empty — nothing to save."));
                    return;
                }
                if (mine.size() >= 32 && !mine.containsKey(name)) {
                    player.sendSystemMessage(Component.literal("[BeatCraft] Max 32 playlists reached."));
                    return;
                }
                if (name.isEmpty()) {
                    int n = mine.size() + 1;
                    while (mine.containsKey("Playlist " + n)) n++;
                    name = "Playlist " + n;
                }
                List<TrackInfo> tracks = new ArrayList<>();
                if (source.current != null) tracks.add(source.current);
                for (TrackInfo t : source.queue) {
                    if (tracks.size() >= ServerConfig.get().maxQueueSize) break;
                    tracks.add(t);
                }
                mine.put(name, tracks);
                saveState();
                sendPlaylistList(player);
                sendPlaylistDetail(player, name, tracks);
                player.sendSystemMessage(Component.literal("[BeatCraft] Saved playlist \"" + name + "\" (" + tracks.size() + " tracks)."));
            }
            case ADD_TRACK -> {
                TrackInfo normTrack = normalizeTrack(track);
                if (normTrack == null) return;
                if (mine.size() >= 32 && !mine.containsKey(name)) {
                    player.sendSystemMessage(Component.literal("[BeatCraft] Max 32 playlists reached."));
                    return;
                }
                if (name.isEmpty()) {
                    int n = mine.size() + 1;
                    while (mine.containsKey("Playlist " + n)) n++;
                    name = "Playlist " + n;
                }
                List<TrackInfo> tracks = mine.computeIfAbsent(name, k -> new ArrayList<>());
                if (tracks.size() >= ServerConfig.get().maxQueueSize) {
                    player.sendSystemMessage(Component.literal("[BeatCraft] Playlist \"" + name + "\" is full."));
                    return;
                }
                tracks.add(normTrack);
                saveState();
                sendPlaylistList(player);
                sendPlaylistDetail(player, name, tracks);
                player.sendSystemMessage(Component.literal("[BeatCraft] Added \"" + track.title() + "\" to \"" + name + "\"."));
            }
            case REMOVE_TRACK -> {
                List<TrackInfo> tracks = mine.get(name);
                if (tracks != null && indexArg >= 0 && indexArg < tracks.size()) {
                    tracks.remove(indexArg);
                    saveState();
                    sendPlaylistList(player);
                    sendPlaylistDetail(player, name, tracks);
                }
            }
            case PLAY, ENQUEUE -> {
                List<TrackInfo> tracks = mine.get(name);
                if (tracks == null || tracks.isEmpty()) return;
                if (mode == PlayMode.GLOBAL && !canControlGlobal(player)) return;
                if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, speakerPos)) return;
                if (mode == PlayMode.JAM && !PLAYER_JAM.containsKey(pid)) return;

                QueueRoom target = getRoom(pid, mode, dim, speakerPos);
                if (target == null) return;

                int startFrom = (action == PlaylistAction.PLAY && indexArg >= 0 && indexArg < tracks.size()) ? indexArg : 0;
                boolean startNow = (action == PlaylistAction.PLAY) || target.current == null;
                if (action == PlaylistAction.PLAY) {
                    target.queue.clear();
                    target.current = tracks.get(startFrom);
                    target.startedEpochMs = System.currentTimeMillis();
                    target.paused = false;
                    target.chunkPaused = false;
                    target.disconnectPaused = false;
                    target.pausedPositionMs = 0L;
                    target.channelPaused = false;
                    target.trackSeq++;
                    for (int i = startFrom + 1; i < tracks.size() && target.queue.size() < ServerConfig.get().maxQueueSize; i++) {
                        target.queue.add(tracks.get(i));
                    }
                } else {
                    int startIdx = 0;
                    if (target.current == null) {
                        target.current = tracks.get(0);
                        target.startedEpochMs = System.currentTimeMillis();
                        target.paused = false;
                        target.chunkPaused = false;
                        target.disconnectPaused = false;
                        target.pausedPositionMs = 0L;
                        target.channelPaused = false;
                        target.trackSeq++;
                        startIdx = 1;
                    }
                    for (int i = startIdx; i < tracks.size() && target.queue.size() < ServerConfig.get().maxQueueSize; i++) {
                        target.queue.add(tracks.get(i));
                    }
                }

                if (startNow) {
                    if (mode == PlayMode.PERSONAL) {
                        PLAYER_ACTIVE_CHANNEL.put(pid, PlayMode.PERSONAL);
                        GLOBAL_SUBSCRIBERS.remove(pid);
                    } else if (mode == PlayMode.GLOBAL) {
                        pausePersonalIfSwitchingAway(pid);
                        PLAYER_ACTIVE_CHANNEL.put(pid, PlayMode.GLOBAL);
                        GLOBAL_SUBSCRIBERS.add(pid);
                    } else if (mode == PlayMode.JAM) {
                        pausePersonalIfSwitchingAway(pid);
                        PLAYER_ACTIVE_CHANNEL.put(pid, PlayMode.JAM);
                        GLOBAL_SUBSCRIBERS.remove(pid);
                    }
                }
                if (mode == PlayMode.PERSONAL || mode == PlayMode.SPEAKER) {
                    saveState();
                }
                boolean forPlayback = (mode == PlayMode.SPEAKER) || startNow
                        || PLAYER_ACTIVE_CHANNEL.getOrDefault(pid, PlayMode.PERSONAL) == mode;
                broadcastRoom(player, mode, dim, speakerPos, target, forPlayback, server);
            }
            case DELETE -> {
                if (mine.remove(name) != null) {
                    saveState();
                    sendPlaylistList(player);
                }
            }
        }
    }

    private static void sendPlaylistDetail(ServerPlayer player, String name, List<TrackInfo> tracks) {
        if (player.hasDisconnected()) return;
        ServerPlayNetworking.send(player, new PlaylistDetailPayload(name, List.copyOf(tracks)));
    }

    private static void sendPlaylistList(ServerPlayer player) {
        if (player.hasDisconnected()) return;
        Map<String, List<TrackInfo>> mine = PLAYER_PLAYLISTS.get(player.getUUID());
        List<PlaylistSummary> list = new ArrayList<>();
        if (mine != null) {
            for (var entry : mine.entrySet()) {
                list.add(new PlaylistSummary(entry.getKey(), entry.getValue().size()));
            }
        }
        ServerPlayNetworking.send(player, new PlaylistListPayload(list));
    }
}
