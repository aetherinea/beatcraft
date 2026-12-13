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

    public enum PlayMode {
        PERSONAL, GLOBAL, JAM, SPEAKER
    }

    public enum ControlAction {
        PLAY_PAUSE, SKIP, LOOP, CLEAR, JOIN_GLOBAL, LEAVE_GLOBAL, REMOVE_AT, MOVE_TOP, REQUEST_SYNC, PLAY_AT
    }

    public enum JamAction {
        CREATE, LEAVE, REQUEST_JOIN, ACCEPT_REQUEST, DENY_REQUEST, REQUEST_LIST
    }

    public enum PlaylistAction {
        REQUEST_LIST, SAVE_CURRENT, PLAY, ENQUEUE, DELETE
    }

    public record PlaylistSummary(String name, int trackCount) {
        public static final StreamCodec<RegistryFriendlyByteBuf, PlaylistSummary> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(48), PlaylistSummary::name,
                ByteBufCodecs.VAR_INT, PlaylistSummary::trackCount,
                PlaylistSummary::new
        );
    }

    public record TrackInfo(String videoId, String title, String author, long durationMs) {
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
                buf.writeUUID(val.sessionId);
                buf.writeUtf(val.name, 64);
                buf.writeUtf(val.hostName, 32);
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
                buf.writeUUID(val.playerId);
                buf.writeUtf(val.name, 32);
            }
        };
    }

    public record ClientHelloPayload(String modVersion) implements CustomPacketPayload {
        public static final Type<ClientHelloPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "client_hello"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientHelloPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(64), ClientHelloPayload::modVersion,
                ClientHelloPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record SearchRequestPayload(String query, boolean enqueue, boolean playNow, int modeOrdinal, BlockPos speakerPos) implements CustomPacketPayload {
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
                buf.writeUUID(val.targetId);
                buf.writeUtf(val.textArg, 64);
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
            boolean looping,
            boolean globalSubscribed,
            List<TrackInfo> queue
    ) implements CustomPacketPayload {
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
                boolean looping = buf.readBoolean();
                boolean globalSub = buf.readBoolean();
                int qSize = Math.clamp(buf.readVarInt(), 0, 256);
                List<TrackInfo> q = new ArrayList<>(qSize);
                for (int i = 0; i < qSize; i++) q.add(TrackInfo.CODEC.decode(buf));
                return new SyncStatePayload(mode, pos, forPlayback, hasTrack, current, posMs, epochMs, paused, looping, globalSub, q);
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, SyncStatePayload val) {
                buf.writeVarInt(val.modeOrdinal);
                BlockPos.STREAM_CODEC.encode(buf, val.speakerPos);
                buf.writeBoolean(val.forPlayback);
                buf.writeBoolean(val.hasTrack);
                if (val.hasTrack) TrackInfo.CODEC.encode(buf, val.currentTrack);
                buf.writeVarLong(val.positionMs);
                buf.writeVarLong(val.serverEpochMs);
                buf.writeBoolean(val.paused);
                buf.writeBoolean(val.looping);
                buf.writeBoolean(val.globalSubscribed);
                int qSize = Math.min(val.queue.size(), 256);
                buf.writeVarInt(qSize);
                for (int i = 0; i < qSize; i++) TrackInfo.CODEC.encode(buf, val.queue.get(i));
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
                buf.writeUUID(val.sessionId);
                buf.writeUtf(val.sessionName, 64);
                buf.writeUtf(val.hostName, 32);
                int mCount = Math.min(val.members.size(), 64);
                buf.writeVarInt(mCount);
                for (int i = 0; i < mCount; i++) JamMemberInfo.CODEC.encode(buf, val.members.get(i));
                int rCount = Math.min(val.pendingRequests.size(), 64);
                buf.writeVarInt(rCount);
                for (int i = 0; i < rCount; i++) JamMemberInfo.CODEC.encode(buf, val.pendingRequests.get(i));
                int aCount = Math.min(val.availableSessions.size(), 64);
                buf.writeVarInt(aCount);
                for (int i = 0; i < aCount; i++) JamSessionSummary.CODEC.encode(buf, val.availableSessions.get(i));
            }
        };
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record SearchResultsPayload(List<TrackInfo> results) implements CustomPacketPayload {
        public static final Type<SearchResultsPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "search_res"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SearchResultsPayload> CODEC = StreamCodec.composite(
                TrackInfo.CODEC.apply(ByteBufCodecs.list(16)), SearchResultsPayload::results,
                SearchResultsPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record PlaylistActionPayload(int actionOrdinal, int targetModeOrdinal, BlockPos speakerPos, String playlistName) implements CustomPacketPayload {
        public static final Type<PlaylistActionPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "playlist_action"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlaylistActionPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, PlaylistActionPayload::actionOrdinal,
                ByteBufCodecs.VAR_INT, PlaylistActionPayload::targetModeOrdinal,
                BlockPos.STREAM_CODEC, PlaylistActionPayload::speakerPos,
                ByteBufCodecs.stringUtf8(48), PlaylistActionPayload::playlistName,
                PlaylistActionPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record PlaylistListPayload(List<PlaylistSummary> playlists) implements CustomPacketPayload {
        public static final Type<PlaylistListPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "playlist_list"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlaylistListPayload> CODEC = StreamCodec.composite(
                PlaylistSummary.CODEC.apply(ByteBufCodecs.list(32)), PlaylistListPayload::playlists,
                PlaylistListPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record OpenMenuPayload(int modeOrdinal, BlockPos speakerPos) implements CustomPacketPayload {
        public static final Type<OpenMenuPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "open_menu"));
        public static final StreamCodec<RegistryFriendlyByteBuf, OpenMenuPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, OpenMenuPayload::modeOrdinal,
                BlockPos.STREAM_CODEC, OpenMenuPayload::speakerPos,
                OpenMenuPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static void registerAll() {
        PayloadTypeRegistry.serverboundPlay().register(ClientHelloPayload.TYPE, ClientHelloPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(SearchRequestPayload.TYPE, SearchRequestPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ControlActionPayload.TYPE, ControlActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(JamActionPayload.TYPE, JamActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(PlaylistActionPayload.TYPE, PlaylistActionPayload.CODEC);

        PayloadTypeRegistry.clientboundPlay().register(SyncStatePayload.TYPE, SyncStatePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(JamStatePayload.TYPE, JamStatePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SearchResultsPayload.TYPE, SearchResultsPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(OpenMenuPayload.TYPE, OpenMenuPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(PlaylistListPayload.TYPE, PlaylistListPayload.CODEC);
    }
}
