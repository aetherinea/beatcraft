package com.beatcraft.server;

import com.beatcraft.BeatCraftMod;
import com.beatcraft.config.ServerConfig;
import com.beatcraft.network.BeatCraftPayloads;
import com.beatcraft.network.BeatCraftPayloads.ControlAction;
import com.beatcraft.network.BeatCraftPayloads.PlayMode;
import com.beatcraft.network.BeatCraftPayloads.SearchResultsPayload;
import com.beatcraft.network.BeatCraftPayloads.SyncStatePayload;
import com.beatcraft.network.BeatCraftPayloads.TrackInfo;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;

public final class ServerQueueManager {
    private static final double MAX_SPEAKER_INTERACT_DIST_SQ = 64.0;
    private static final long SEARCH_COOLDOWN_MS = 1200L;
    private static final long CONTROL_COOLDOWN_MS = 200L;

    private static final Set<String> ALLOWED_YT_HOSTS = Set.of(
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be"
    );

    private static ExecutorService resolverPool;
    private static AudioPlayerManager playerManager;

    private record SpeakerKey(ResourceKey<Level> dimension, BlockPos pos) {}

    private static final class QueueRoom {
        TrackInfo current = null;
        long startedEpochMs = 0L;
        long pausedPositionMs = 0L;
        boolean paused = false;
        boolean looping = false;
        final List<TrackInfo> queue = new ArrayList<>();

        long currentPositionMs() {
            if (current == null) return 0L;
            if (paused) return pausedPositionMs;
            return Math.max(0L, System.currentTimeMillis() - startedEpochMs);
        }
    }

    private static final QueueRoom GLOBAL_ROOM = new QueueRoom();
    private static final Map<UUID, QueueRoom> PERSONAL_ROOMS = new HashMap<>();
    private static final Map<SpeakerKey, QueueRoom> SPEAKER_ROOMS = new HashMap<>();
    private static final Set<UUID> GLOBAL_SUBSCRIBERS = new HashSet<>();
    private static final Map<UUID, Long> LAST_SEARCH_MS = new HashMap<>();
    private static final Map<UUID, Long> LAST_CONTROL_MS = new HashMap<>();

    private ServerQueueManager() {}

    public static void init() {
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
        playerManager = new DefaultAudioPlayerManager();
        playerManager.registerSourceManager(new YoutubeAudioSourceManager());
    }

    public static void shutdown() {
        if (resolverPool != null) resolverPool.shutdownNow();
        if (playerManager != null) playerManager.shutdown();
        PERSONAL_ROOMS.clear();
        SPEAKER_ROOMS.clear();
        GLOBAL_SUBSCRIBERS.clear();
        LAST_SEARCH_MS.clear();
        LAST_CONTROL_MS.clear();
        GLOBAL_ROOM.current = null;
        GLOBAL_ROOM.queue.clear();
    }

    public static void onPlayerDisconnect(UUID playerId) {
        PERSONAL_ROOMS.remove(playerId);
        GLOBAL_SUBSCRIBERS.remove(playerId);
        LAST_SEARCH_MS.remove(playerId);
        LAST_CONTROL_MS.remove(playerId);
    }

    public static void registerNetworking() {
        ServerPlayNetworking.registerGlobalReceiver(BeatCraftPayloads.SearchRequestPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    ServerPlayer player = context.player();
                    int modeIdx = payload.modeOrdinal();
                    if (modeIdx < 0 || modeIdx >= PlayMode.values().length) return;
                    PlayMode mode = PlayMode.values()[modeIdx];

                    if (mode == PlayMode.GLOBAL && !canControlGlobal(player)) return;
                    if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, payload.speakerPos())) return;

                    long now = System.currentTimeMillis();
                    Long prev = LAST_SEARCH_MS.get(player.getUUID());
                    if (prev != null && now - prev < SEARCH_COOLDOWN_MS) return;
                    LAST_SEARCH_MS.put(player.getUUID(), now);

                    String raw = payload.query().trim();
                    if (raw.isEmpty() || raw.length() > 256) return;

                    String identifier = sanitizeIdentifier(raw);
                    if (identifier == null) {
                        ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                        return;
                    }

                    ResourceKey<Level> dim = player.level().dimension();
                    BlockPos speakerPos = payload.speakerPos();

                    try {
                        resolverPool.submit(() -> playerManager.loadItem(identifier, new AudioLoadResultHandler() {
                            @Override
                            public void trackLoaded(AudioTrack track) {
                                TrackInfo info = toInfo(track);
                                context.server().execute(() -> {
                                    if (player.hasDisconnected()) return;
                                    if (payload.enqueueFirst()) {
                                        enqueue(player, mode, dim, speakerPos, info, context.server());
                                    } else {
                                        ServerPlayNetworking.send(player, new SearchResultsPayload(List.of(info)));
                                    }
                                });
                            }

                            @Override
                            public void playlistLoaded(AudioPlaylist playlist) {
                                List<TrackInfo> list = playlist.getTracks().stream().limit(8).map(ServerQueueManager::toInfo).toList();
                                context.server().execute(() -> {
                                    if (player.hasDisconnected()) return;
                                    if (payload.enqueueFirst() && !list.isEmpty()) {
                                        enqueue(player, mode, dim, speakerPos, list.get(0), context.server());
                                    } else {
                                        ServerPlayNetworking.send(player, new SearchResultsPayload(list));
                                    }
                                });
                            }

                            @Override
                            public void noMatches() {
                                context.server().execute(() -> {
                                    if (!player.hasDisconnected()) ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                                });
                            }

                            @Override
                            public void loadFailed(FriendlyException exception) {
                                context.server().execute(() -> {
                                    if (!player.hasDisconnected()) ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                                });
                            }
                        }));
                    } catch (RejectedExecutionException ignored) {
                        ServerPlayNetworking.send(player, new SearchResultsPayload(List.of()));
                    }
                })
        );

        ServerPlayNetworking.registerGlobalReceiver(BeatCraftPayloads.ControlActionPayload.TYPE, (payload, context) ->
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
    }

    private static String sanitizeIdentifier(String raw) {
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            try {
                URI uri = URI.create(raw);
                String host = uri.getHost();
                if (host == null || !ALLOWED_YT_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
                    return null;
                }
                if (uri.getUserInfo() != null || uri.getPort() != -1) {
                    return null;
                }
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
        if (!level.getBlockState(pos).is(BeatCraftMod.SPEAKER_BLOCK)) return false;
        return player.distanceToSqr(Vec3.atCenterOf(pos)) <= MAX_SPEAKER_INTERACT_DIST_SQ;
    }

    private static TrackInfo toInfo(AudioTrack t) {
        return new TrackInfo(t.getIdentifier(), t.getInfo().title, t.getInfo().author, Math.max(1L, t.getDuration()));
    }

    private static QueueRoom getRoom(UUID playerId, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos) {
        return switch (mode) {
            case PERSONAL -> PERSONAL_ROOMS.computeIfAbsent(playerId, k -> new QueueRoom());
            case GLOBAL -> GLOBAL_ROOM;
            case SPEAKER -> SPEAKER_ROOMS.computeIfAbsent(new SpeakerKey(dim, speakerPos), k -> new QueueRoom());
        };
    }

    private static void enqueue(ServerPlayer player, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos, TrackInfo track, MinecraftServer server) {
        if (mode == PlayMode.GLOBAL && !canControlGlobal(player)) return;
        if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, speakerPos)) return;

        QueueRoom room = getRoom(player.getUUID(), mode, dim, speakerPos);
        if (room.current == null) {
            room.current = track;
            room.startedEpochMs = System.currentTimeMillis();
            room.paused = false;
            room.pausedPositionMs = 0L;
        } else if (room.queue.size() < ServerConfig.get().maxQueueSize) {
            room.queue.add(track);
        }
        if (mode == PlayMode.GLOBAL) GLOBAL_SUBSCRIBERS.add(player.getUUID());
        broadcastRoom(player, mode, dim, speakerPos, room, server);
    }

    private static void handleControl(ServerPlayer player, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos, ControlAction action, int idx, MinecraftServer server) {
        if (mode == PlayMode.GLOBAL && !canControlGlobal(player)) {
            if (action != ControlAction.JOIN_GLOBAL && action != ControlAction.LEAVE_GLOBAL) return;
        }
        if (mode == PlayMode.SPEAKER && !isValidSpeakerInteraction(player, speakerPos)) return;

        QueueRoom room = getRoom(player.getUUID(), mode, dim, speakerPos);
        switch (action) {
            case PLAY_PAUSE -> {
                if (room.current != null) {
                    if (room.paused) {
                        room.startedEpochMs = System.currentTimeMillis() - room.pausedPositionMs;
                        room.paused = false;
                    } else {
                        room.pausedPositionMs = room.currentPositionMs();
                        room.paused = true;
                    }
                }
            }
            case SKIP -> advanceRoom(room);
            case LOOP -> room.looping = !room.looping;
            case CLEAR -> {
                room.queue.clear();
                room.current = null;
                room.paused = false;
            }
            case REMOVE_AT -> {
                if (idx >= 0 && idx < room.queue.size()) room.queue.remove(idx);
            }
            case JOIN_GLOBAL -> GLOBAL_SUBSCRIBERS.add(player.getUUID());
            case LEAVE_GLOBAL -> GLOBAL_SUBSCRIBERS.remove(player.getUUID());
        }
        broadcastRoom(player, mode, dim, speakerPos, room, server);
    }

    private static void advanceRoom(QueueRoom room) {
        if (room.looping && room.current != null) {
            room.startedEpochMs = System.currentTimeMillis();
            room.pausedPositionMs = 0L;
            room.paused = false;
            return;
        }
        if (!room.queue.isEmpty()) {
            room.current = room.queue.remove(0);
            room.startedEpochMs = System.currentTimeMillis();
            room.pausedPositionMs = 0L;
            room.paused = false;
        } else {
            room.current = null;
            room.paused = false;
            room.pausedPositionMs = 0L;
        }
    }

    public static void tick(MinecraftServer server) {
        checkAdvance(GLOBAL_ROOM, PlayMode.GLOBAL, Level.OVERWORLD, BlockPos.ZERO, null, server);
        for (var entry : PERSONAL_ROOMS.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
            if (p != null) checkAdvance(entry.getValue(), PlayMode.PERSONAL, p.level().dimension(), BlockPos.ZERO, p, server);
        }
        var it = SPEAKER_ROOMS.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            SpeakerKey key = entry.getKey();
            ServerLevel lvl = server.getLevel(key.dimension());
            if (lvl != null && lvl.isLoaded(key.pos()) && !lvl.getBlockState(key.pos()).is(BeatCraftMod.SPEAKER_BLOCK)) {
                it.remove();
                continue;
            }
            checkAdvance(entry.getValue(), PlayMode.SPEAKER, key.dimension(), key.pos(), null, server);
        }
    }

    private static void checkAdvance(QueueRoom room, PlayMode mode, ResourceKey<Level> dim, BlockPos pos, ServerPlayer owner, MinecraftServer server) {
        if (room.current != null && !room.paused && room.currentPositionMs() >= room.current.durationMs()) {
            advanceRoom(room);
            broadcastRoom(owner, mode, dim, pos, room, server);
        }
    }

    private static void broadcastRoom(ServerPlayer actor, PlayMode mode, ResourceKey<Level> dim, BlockPos speakerPos, QueueRoom room, MinecraftServer server) {
        long now = System.currentTimeMillis();
        SyncStatePayload base = new SyncStatePayload(
                mode.ordinal(),
                speakerPos,
                room.current != null,
                room.current != null ? room.current : new TrackInfo("", "", "", 0L),
                room.currentPositionMs(),
                now,
                room.paused,
                room.looping,
                false,
                List.copyOf(room.queue)
        );

        if (mode == PlayMode.PERSONAL && actor != null) {
            sendSync(actor, base, GLOBAL_SUBSCRIBERS.contains(actor.getUUID()));
        } else if (mode == PlayMode.GLOBAL) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (ModCheckHandler.isModded(p.getUUID())) {
                    sendSync(p, base, GLOBAL_SUBSCRIBERS.contains(p.getUUID()));
                }
            }
        } else if (mode == PlayMode.SPEAKER) {
            double maxDistSq = Math.pow(ServerConfig.get().speakerRangeBlocks + 8, 2);
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (ModCheckHandler.isModded(p.getUUID())
                        && p.level().dimension().equals(dim)
                        && p.distanceToSqr(speakerPos.getX() + 0.5, speakerPos.getY() + 0.5, speakerPos.getZ() + 0.5) <= maxDistSq) {
                    sendSync(p, base, GLOBAL_SUBSCRIBERS.contains(p.getUUID()));
                }
            }
        }
    }

    private static void sendSync(ServerPlayer player, SyncStatePayload s, boolean globalSub) {
        if (player.hasDisconnected()) return;
        ServerPlayNetworking.send(player, new SyncStatePayload(
                s.modeOrdinal(), s.speakerPos(), s.hasTrack(), s.currentTrack(),
                s.positionMs(), s.serverEpochMs(), s.paused(), s.looping(), globalSub, s.queue()
        ));
    }

    public static void removeSpeaker(ResourceKey<Level> dim, BlockPos pos, MinecraftServer server) {
        QueueRoom removed = SPEAKER_ROOMS.remove(new SpeakerKey(dim, pos));
        if (removed != null) {
            removed.current = null;
            removed.queue.clear();
            broadcastRoom(null, PlayMode.SPEAKER, dim, pos, removed, server);
        }
    }
}
