package com.beatcraft.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class BeatCraftPayloads {
    private BeatCraftPayloads() {}

    private static final UUID ZERO_UUID = new UUID(0L, 0L);

    private static String clampStr(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    public enum PlayMode {
        PERSONAL, GLOBAL, JAM, SPEAKER
    }

    public enum LoopMode {
        OFF, SONG, QUEUE
    }

    public enum ControlAction {
        PLAY_PAUSE, SKIP, LOOP, SHUFFLE, CLEAR, JOIN_GLOBAL, LEAVE_GLOBAL, REMOVE_AT, MOVE_TOP, REQUEST_SYNC, PLAY_AT
    }

    public enum JamAction {
        CREATE, LEAVE, REQUEST_JOIN, ACCEPT_REQUEST, DENY_REQUEST, REQUEST_LIST
    }

    public enum PlaylistAction {
        REQUEST_LIST, SAVE_CURRENT, CREATE_EMPTY, PLAY, ENQUEUE, DELETE, REQUEST_DETAIL, ADD_TRACK, REMOVE_TRACK
    }

    public record PlaylistSummary(String name, int trackCount) {
        public PlaylistSummary {
            name = clampStr(name, 48);
        }
        public static final StreamCodec<RegistryFriendlyByteBuf, PlaylistSummary> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(48), PlaylistSummary::name,
                ByteBufCodecs.VAR_INT, PlaylistSummary::trackCount,
                PlaylistSummary::new
        );
    }

    public record TrackInfo(String videoId, String title, String author, long durationMs) {
        public TrackInfo {
            videoId = clampStr(videoId, 64);
            title = clampStr(title, 256);
            author = clampStr(author, 128);
            durationMs = Math.max(0L, durationMs);
        }
        public static final StreamCodec<RegistryFriendlyByteBuf, TrackInfo> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(64), TrackInfo::videoId,
                ByteBufCodecs.stringUtf8(256), TrackInfo::title,
                ByteBufCodecs.stringUtf8(128), TrackInfo::author,
                ByteBufCodecs.VAR_LONG, TrackInfo::durationMs,
                TrackInfo::new
        );
    }

    public record JamSessionSummary(UUID sessionId, String name, String hostName, int memberCount, boolean requestedByMe) {
        public static final StreamCodec<RegistryFriendlyByteBuf, JamSessionSummary> CODEC = new StreamCodec<>() {
            @Override
            public JamSessionSummary decode(RegistryFriendlyByteBuf buf) {
                return new JamSessionSummary(buf.readUUID(), buf.readUtf(64), buf.readUtf(32), buf.readVarInt(), buf.readBoolean());
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, JamSessionSummary val) {
                buf.writeUUID(val.sessionId != null ? val.sessionId : ZERO_UUID);
                buf.writeUtf(clampStr(val.name, 64), 64);
                buf.writeUtf(clampStr(val.hostName, 32), 32);
                buf.writeVarInt(val.memberCount);
                buf.writeBoolean(val.requestedByMe);
            }
        };
    }

    public record JamMemberInfo(UUID playerId, String name) {
        public static final StreamCodec<RegistryFriendlyByteBuf, JamMemberInfo> CODEC = new StreamCodec<>() {
            @Override
            public JamMemberInfo decode(RegistryFriendlyByteBuf buf) {
                return new JamMemberInfo(buf.readUUID(), buf.readUtf(32));
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, JamMemberInfo val) {
                buf.writeUUID(val.playerId != null ? val.playerId : ZERO_UUID);
                buf.writeUtf(clampStr(val.name, 32), 32);
            }
        };
    }

    public record ClientHelloPayload(String modVersion) implements CustomPacketPayload {
        public ClientHelloPayload {
            modVersion = clampStr(modVersion, 64);
        }
        public static final Type<ClientHelloPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "client_hello"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientHelloPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(64), ClientHelloPayload::modVersion,
                ClientHelloPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record SearchRequestPayload(String query, boolean enqueue, boolean playNow, int modeOrdinal, BlockPos speakerPos) implements CustomPacketPayload {
        public SearchRequestPayload {
            query = clampStr(query, 256);
            if (speakerPos == null) speakerPos = BlockPos.ZERO;
        }
        public static final Type<SearchRequestPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "search_req"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SearchRequestPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(256), SearchRequestPayload::query,
                ByteBufCodecs.BOOL, SearchRequestPayload::enqueue,
                ByteBufCodecs.BOOL, SearchRequestPayload::playNow,
                ByteBufCodecs.VAR_INT, SearchRequestPayload::modeOrdinal,
                BlockPos.STREAM_CODEC, SearchRequestPayload::speakerPos,
                SearchRequestPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record ControlActionPayload(int actionOrdinal, int modeOrdinal, int indexArg, BlockPos speakerPos) implements CustomPacketPayload {
        public ControlActionPayload {
            if (speakerPos == null) speakerPos = BlockPos.ZERO;
        }
        public static final Type<ControlActionPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "control_action"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ControlActionPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, ControlActionPayload::actionOrdinal,
                ByteBufCodecs.VAR_INT, ControlActionPayload::modeOrdinal,
                ByteBufCodecs.VAR_INT, ControlActionPayload::indexArg,
                BlockPos.STREAM_CODEC, ControlActionPayload::speakerPos,
                ControlActionPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record JamActionPayload(int actionOrdinal, UUID targetId, String textArg) implements CustomPacketPayload {
        public static final Type<JamActionPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "jam_action"));
        public static final StreamCodec<RegistryFriendlyByteBuf, JamActionPayload> CODEC = new StreamCodec<>() {
            @Override
            public JamActionPayload decode(RegistryFriendlyByteBuf buf) {
                return new JamActionPayload(buf.readVarInt(), buf.readUUID(), buf.readUtf(64));
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, JamActionPayload val) {
                buf.writeVarInt(val.actionOrdinal);
                buf.writeUUID(val.targetId != null ? val.targetId : ZERO_UUID);
                buf.writeUtf(clampStr(val.textArg, 64), 64);
            }
        };
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record SyncStatePayload(
            int modeOrdinal,
            BlockPos speakerPos,
            boolean forPlayback,
            boolean hasTrack,
            TrackInfo currentTrack,
            long positionMs,
            long serverEpochMs,
            boolean paused,
            int loopModeOrdinal,
            int trackSeq,
            boolean globalSubscribed,
            List<TrackInfo> queue
    ) implements CustomPacketPayload {
        public LoopMode loopMode() {
            return LoopMode.values()[Math.clamp(loopModeOrdinal, 0, LoopMode.values().length - 1)];
        }

        public static final Type<SyncStatePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "sync_state"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SyncStatePayload> CODEC = new StreamCodec<>() {
            @Override
            public SyncStatePayload decode(RegistryFriendlyByteBuf buf) {
                int mode = buf.readVarInt();
                BlockPos pos = BlockPos.STREAM_CODEC.decode(buf);
                boolean forPlayback = buf.readBoolean();
                boolean hasTrack = buf.readBoolean();
                TrackInfo current = hasTrack ? TrackInfo.CODEC.decode(buf) : new TrackInfo("", "", "", 0L);
                long posMs = buf.readVarLong();
                long epochMs = buf.readVarLong();
                boolean paused = buf.readBoolean();
                int loopOrd = buf.readVarInt();
                int trackSeq = buf.readVarInt();
                boolean globalSub = buf.readBoolean();
                int rawSize = Math.max(0, buf.readVarInt());
                List<TrackInfo> q = new ArrayList<>(Math.min(rawSize, 256));
                for (int i = 0; i < rawSize; i++) {
                    TrackInfo t = TrackInfo.CODEC.decode(buf);
                    if (i < 256) q.add(t);
                }
                return new SyncStatePayload(mode, pos, forPlayback, hasTrack, current, posMs, epochMs, paused, loopOrd, trackSeq, globalSub, q);
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, SyncStatePayload val) {
                buf.writeVarInt(val.modeOrdinal);
                BlockPos.STREAM_CODEC.encode(buf, val.speakerPos != null ? val.speakerPos : BlockPos.ZERO);
                buf.writeBoolean(val.forPlayback);
                boolean has = val.hasTrack && val.currentTrack != null;
                buf.writeBoolean(has);
                if (has) TrackInfo.CODEC.encode(buf, val.currentTrack);
                buf.writeVarLong(Math.max(0L, val.positionMs));
                buf.writeVarLong(Math.max(0L, val.serverEpochMs));
                buf.writeBoolean(val.paused);
                buf.writeVarInt(val.loopModeOrdinal);
                buf.writeVarInt(val.trackSeq);
                buf.writeBoolean(val.globalSubscribed);
                List<TrackInfo> q = val.queue != null ? val.queue : List.of();
                int qSize = Math.min(q.size(), 256);
                buf.writeVarInt(qSize);
                for (int i = 0; i < qSize; i++) TrackInfo.CODEC.encode(buf, q.get(i));
            }
        };
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record JamStatePayload(
            boolean inSession,
            boolean isHost,
            UUID sessionId,
            String sessionName,
            String hostName,
            List<JamMemberInfo> members,
            List<JamMemberInfo> pendingRequests,
            List<JamSessionSummary> availableSessions
    ) implements CustomPacketPayload {
        public static final Type<JamStatePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "jam_state"));
        public static final StreamCodec<RegistryFriendlyByteBuf, JamStatePayload> CODEC = new StreamCodec<>() {
            @Override
            public JamStatePayload decode(RegistryFriendlyByteBuf buf) {
                boolean inSession = buf.readBoolean();
                boolean isHost = buf.readBoolean();
                UUID sid = buf.readUUID();
                String sName = buf.readUtf(64);
                String hName = buf.readUtf(32);
                int mCount = Math.clamp(buf.readVarInt(), 0, 64);
                List<JamMemberInfo> members = new ArrayList<>(mCount);
                for (int i = 0; i < mCount; i++) members.add(JamMemberInfo.CODEC.decode(buf));
                int rCount = Math.clamp(buf.readVarInt(), 0, 64);
                List<JamMemberInfo> reqs = new ArrayList<>(rCount);
                for (int i = 0; i < rCount; i++) reqs.add(JamMemberInfo.CODEC.decode(buf));
                int aCount = Math.clamp(buf.readVarInt(), 0, 64);
                List<JamSessionSummary> avail = new ArrayList<>(aCount);
                for (int i = 0; i < aCount; i++) avail.add(JamSessionSummary.CODEC.decode(buf));
                return new JamStatePayload(inSession, isHost, sid, sName, hName, members, reqs, avail);
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, JamStatePayload val) {
                buf.writeBoolean(val.inSession);
                buf.writeBoolean(val.isHost);
                buf.writeUUID(val.sessionId != null ? val.sessionId : ZERO_UUID);
                buf.writeUtf(clampStr(val.sessionName, 64), 64);
                buf.writeUtf(clampStr(val.hostName, 32), 32);
                List<JamMemberInfo> ms = val.members != null ? val.members : List.of();
                int mCount = Math.min(ms.size(), 64);
                buf.writeVarInt(mCount);
                for (int i = 0; i < mCount; i++) JamMemberInfo.CODEC.encode(buf, ms.get(i));
                List<JamMemberInfo> rs = val.pendingRequests != null ? val.pendingRequests : List.of();
                int rCount = Math.min(rs.size(), 64);
                buf.writeVarInt(rCount);
                for (int i = 0; i < rCount; i++) JamMemberInfo.CODEC.encode(buf, rs.get(i));
                List<JamSessionSummary> as = val.availableSessions != null ? val.availableSessions : List.of();
                int aCount = Math.min(as.size(), 64);
                buf.writeVarInt(aCount);
                for (int i = 0; i < aCount; i++) JamSessionSummary.CODEC.encode(buf, as.get(i));
            }
        };
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record SearchResultsPayload(List<TrackInfo> results) implements CustomPacketPayload {
        public SearchResultsPayload {
            results = results == null ? List.of() : (results.size() > 16 ? List.copyOf(results.subList(0, 16)) : List.copyOf(results));
        }
        public static final Type<SearchResultsPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "search_res"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SearchResultsPayload> CODEC = StreamCodec.composite(
                TrackInfo.CODEC.apply(ByteBufCodecs.list(16)), SearchResultsPayload::results,
                SearchResultsPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record PlaylistActionPayload(int actionOrdinal, int targetModeOrdinal, BlockPos speakerPos, String playlistName, int indexArg, TrackInfo track) implements CustomPacketPayload {
        public PlaylistActionPayload {
            if (speakerPos == null) speakerPos = BlockPos.ZERO;
            playlistName = clampStr(playlistName, 48);
            if (track == null) track = new TrackInfo("", "", "", 0L);
        }
        public static final Type<PlaylistActionPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "playlist_action"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlaylistActionPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, PlaylistActionPayload::actionOrdinal,
                ByteBufCodecs.VAR_INT, PlaylistActionPayload::targetModeOrdinal,
                BlockPos.STREAM_CODEC, PlaylistActionPayload::speakerPos,
                ByteBufCodecs.stringUtf8(48), PlaylistActionPayload::playlistName,
                ByteBufCodecs.VAR_INT, PlaylistActionPayload::indexArg,
                TrackInfo.CODEC, PlaylistActionPayload::track,
                PlaylistActionPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record PlaylistListPayload(List<PlaylistSummary> playlists) implements CustomPacketPayload {
        public PlaylistListPayload {
            playlists = playlists == null ? List.of() : (playlists.size() > 32 ? List.copyOf(playlists.subList(0, 32)) : List.copyOf(playlists));
        }
        public static final Type<PlaylistListPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "playlist_list"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlaylistListPayload> CODEC = StreamCodec.composite(
                PlaylistSummary.CODEC.apply(ByteBufCodecs.list(32)), PlaylistListPayload::playlists,
                PlaylistListPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record PlaylistDetailPayload(String playlistName, List<TrackInfo> tracks) implements CustomPacketPayload {
        public PlaylistDetailPayload {
            playlistName = clampStr(playlistName, 48);
            tracks = tracks == null ? List.of() : (tracks.size() > 256 ? List.copyOf(tracks.subList(0, 256)) : List.copyOf(tracks));
        }
        public static final Type<PlaylistDetailPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "playlist_detail"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlaylistDetailPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(48), PlaylistDetailPayload::playlistName,
                TrackInfo.CODEC.apply(ByteBufCodecs.list(256)), PlaylistDetailPayload::tracks,
                PlaylistDetailPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record OpenMenuPayload(int modeOrdinal, BlockPos speakerPos) implements CustomPacketPayload {
        public OpenMenuPayload {
            if (speakerPos == null) speakerPos = BlockPos.ZERO;
        }
        public static final Type<OpenMenuPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "open_menu"));
        public static final StreamCodec<RegistryFriendlyByteBuf, OpenMenuPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, OpenMenuPayload::modeOrdinal,
                BlockPos.STREAM_CODEC, OpenMenuPayload::speakerPos,
                OpenMenuPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record ClientErrorReportPayload(String videoId, String sourceKey, String errorSummary) implements CustomPacketPayload {
        public ClientErrorReportPayload {
            videoId = clampStr(videoId, 32);
            sourceKey = clampStr(sourceKey, 96);
            errorSummary = clampStr(errorSummary, 512);
        }
        public static final Type<ClientErrorReportPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "client_error_report"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientErrorReportPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(32), ClientErrorReportPayload::videoId,
                ByteBufCodecs.stringUtf8(96), ClientErrorReportPayload::sourceKey,
                ByteBufCodecs.stringUtf8(512), ClientErrorReportPayload::errorSummary,
                ClientErrorReportPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record ClientErrorReportPayload(String videoId, String sourceKey, String errorSummary) implements CustomPacketPayload {
        public ClientErrorReportPayload {
            videoId = clampStr(videoId, 32);
            sourceKey = clampStr(sourceKey, 96);
            errorSummary = clampStr(errorSummary, 512);
        }
        public static final Type<ClientErrorReportPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "client_error_report"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientErrorReportPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(32), ClientErrorReportPayload::videoId,
                ByteBufCodecs.stringUtf8(96), ClientErrorReportPayload::sourceKey,
                ByteBufCodecs.stringUtf8(512), ClientErrorReportPayload::errorSummary,
                ClientErrorReportPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static void registerAll() {
        PayloadTypeRegistry.serverboundPlay().register(ClientHelloPayload.TYPE, ClientHelloPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(SearchRequestPayload.TYPE, SearchRequestPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ControlActionPayload.TYPE, ControlActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(JamActionPayload.TYPE, JamActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(PlaylistActionPayload.TYPE, PlaylistActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ClientErrorReportPayload.TYPE, ClientErrorReportPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ClientErrorReportPayload.TYPE, ClientErrorReportPayload.CODEC);

        PayloadTypeRegistry.clientboundPlay().register(SyncStatePayload.TYPE, SyncStatePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(JamStatePayload.TYPE, JamStatePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SearchResultsPayload.TYPE, SearchResultsPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(OpenMenuPayload.TYPE, OpenMenuPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(PlaylistListPayload.TYPE, PlaylistListPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(PlaylistDetailPayload.TYPE, PlaylistDetailPayload.CODEC);
    }
}
