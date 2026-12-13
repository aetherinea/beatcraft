package com.beatcraft.server;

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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ServerQueueManager {
    private static final ExecutorService RESOLVER_POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "BeatCraft-Resolver");
        t.setDaemon(true);
        return t;
    });

    private static AudioPlayerManager playerManager;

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
    private static final Map<UUID, QueueRoom> PERSONAL_ROOMS = new ConcurrentHashMap<>();
    private static final Map<BlockPos, QueueRoom> SPEAKER_ROOMS = new ConcurrentHashMap<>();
    private static final Set<UUID> GLOBAL_SUBSCRIBERS = ConcurrentHashMap.newKeySet();

    private ServerQueueManager() {}

    public static void init() {
        playerManager = new DefaultAudioPlayerManager();
        playerManager.registerSourceManager(new YoutubeAudioSourceManager());
    }

    public static void registerNetworking() {
        ServerPlayNetworking.registerGlobalReceiver(BeatCraftPayloads.SearchRequestPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            String raw = payload.query().trim();
            if (raw.isEmpty()) return;

            String identifier = (raw.startsWith("http://") || raw.startsWith("https://")) ? raw : "ytsearch:" + raw;
            RESOLVER_POOL.submit(() -> playerManager.loadItem(identifier, new AudioLoadResultHandler() {
                @Override
                public void trackLoaded(AudioTrack track) {
                    TrackInfo info = toInfo(track);
                    context.server().execute(() -> {
                        if (payload.enqueueFirst()) {
                            enqueue(player, PlayMode.values()[payload.modeOrdinal()], payload.speakerPos(), info, context.server());
                        } else {
                            ServerPlayNetworking.send(player, new SearchResultsPayload(List.of(info)));
                        }
                    });
                }

                @Override
                public void playlistLoaded(AudioPlaylist playlist) {
                    List<TrackInfo> list = playlist.getTracks().stream().limit(8).map(ServerQueueManager::toInfo).toList();
                    context.server().execute(() -> {
                        if (payload.enqueueFirst() && !list.isEmpty()) {
                            enqueue(player, PlayMode.values()[payload.modeOrdinal()], payload.speakerPos(), list.get(0), context.server());
                        } else {
                            ServerPlayNetworking.send(player, new SearchResultsPayload(list));
                        }
                    });
                }

                @Override public void noMatches() {
                    context.server().execute(() -> ServerPlayNetworking.send(player, new SearchResultsPayload(List.of())));
                }

                @Override public void loadFailed(FriendlyException exception) {
                    context.server().execute(() -> ServerPlayNetworking.send(player, new SearchResultsPayload(List.of())));
                }
            }));
        });

        ServerPlayNetworking.registerGlobalReceiver(BeatCraftPayloads.ControlActionPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            PlayMode mode = PlayMode.values()[Math.clamp(payload.modeOrdinal(), 0, PlayMode.values().length - 1)];
            ControlAction action = ControlAction.values()[Math.clamp(payload.actionOrdinal(), 0, ControlAction.values().length - 1)];
            handleControl(player, mode, payload.speakerPos(), action, payload.indexArg(), context.server());
        });
    }

    private static TrackInfo toInfo(AudioTrack t) {
        return new TrackInfo(t.getIdentifier(), t.getInfo().title, t.getInfo().author, Math.max(1L, t.getDuration()));
    }

    private static QueueRoom getRoom(UUID playerId, PlayMode mode, BlockPos speakerPos) {
        return switch (mode) {
            case PERSONAL -> PERSONAL_ROOMS.computeIfAbsent(playerId, k -> new QueueRoom());
            case GLOBAL -> GLOBAL_ROOM;
            case SPEAKER -> SPEAKER_ROOMS.computeIfAbsent(speakerPos, k -> new QueueRoom());
        };
    }

    private static void enqueue(ServerPlayer player, PlayMode mode, BlockPos speakerPos, TrackInfo track, MinecraftServer server) {
        QueueRoom room = getRoom(player.getUUID(), mode, speakerPos);
        synchronized (room) {
            if (room.current == null) {
                room.current = track;
                room.startedEpochMs = System.currentTimeMillis();
                room.paused = false;
                room.pausedPositionMs = 0L;
            } else if (room.queue.size() < ServerConfig.get().maxQueueSize) {
                room.queue.add(track);
            }
        }
        if (mode == PlayMode.GLOBAL) GLOBAL_SUBSCRIBERS.add(player.getUUID());
        broadcastRoom(player, mode, speakerPos, room, server);
    }

    private static void handleControl(ServerPlayer player, PlayMode mode, BlockPos speakerPos, ControlAction action, int idx, MinecraftServer server) {
        if (mode == PlayMode.GLOBAL && !ServerConfig.get().allowGlobalControlForAll && !player.hasPermissions(2)) {
            if (action != ControlAction.JOIN_GLOBAL && action != ControlAction.LEAVE_GLOBAL) return;
        }
        QueueRoom room = getRoom(player.getUUID(), mode, speakerPos);
        synchronized (room) {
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
        }
        broadcastRoom(player, mode, speakerPos, room, server);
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
        checkAdvance(GLOBAL_ROOM, PlayMode.GLOBAL, BlockPos.ZERO, null, server);
        for (var entry : PERSONAL_ROOMS.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
            if (p != null) checkAdvance(entry.getValue(), PlayMode.PERSONAL, BlockPos.ZERO, p, server);
        }
        for (var entry : SPEAKER_ROOMS.entrySet()) {
            checkAdvance(entry.getValue(), PlayMode.SPEAKER, entry.getKey(), null, server);
        }
    }

    private static void checkAdvance(QueueRoom room, PlayMode mode, BlockPos pos, ServerPlayer owner, MinecraftServer server) {
        boolean changed = false;
        synchronized (room) {
            if (room.current != null && !room.paused && room.currentPositionMs() >= room.current.durationMs()) {
                advanceRoom(room);
                changed = true;
            }
        }
        if (changed) broadcastRoom(owner, mode, pos, room, server);
    }

    private static void broadcastRoom(ServerPlayer actor, PlayMode mode, BlockPos speakerPos, QueueRoom room, MinecraftServer server) {
        long now = System.currentTimeMillis();
        SyncStatePayload base;
        synchronized (room) {
            base = new SyncStatePayload(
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
        }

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
                if (ModCheckHandler.isModded(p.getUUID()) && p.distanceToSqr(speakerPos.getX() + 0.5, speakerPos.getY() + 0.5, speakerPos.getZ() + 0.5) <= maxDistSq) {
                    sendSync(p, base, GLOBAL_SUBSCRIBERS.contains(p.getUUID()));
                }
            }
        }
    }

    private static void sendSync(ServerPlayer player, SyncStatePayload s, boolean globalSub) {
        ServerPlayNetworking.send(player, new SyncStatePayload(
                s.modeOrdinal(), s.speakerPos(), s.hasTrack(), s.currentTrack(),
                s.positionMs(), s.serverEpochMs(), s.paused(), s.looping(), globalSub, s.queue()
        ));
    }

    public static void removeSpeaker(BlockPos pos, MinecraftServer server) {
        QueueRoom removed = SPEAKER_ROOMS.remove(pos);
        if (removed != null) {
            synchronized (removed) {
                removed.current = null;
                removed.queue.clear();
            }
            broadcastRoom(null, PlayMode.SPEAKER, pos, removed, server);
        }
    }
}
