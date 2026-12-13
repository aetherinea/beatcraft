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

public final class BeatCraftPayloads {
    private BeatCraftPayloads() {}

    public enum PlayMode {
        PERSONAL, GLOBAL, SPEAKER
    }

    public enum ControlAction {
        PLAY_PAUSE, SKIP, LOOP, CLEAR, JOIN_GLOBAL, LEAVE_GLOBAL, REMOVE_AT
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

    public record ClientHelloPayload(String modVersion) implements CustomPacketPayload {
        public static final Type<ClientHelloPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "client_hello"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientHelloPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(64), ClientHelloPayload::modVersion,
                ClientHelloPayload::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record SearchRequestPayload(String query, boolean enqueueFirst, int modeOrdinal, BlockPos speakerPos) implements CustomPacketPayload {
        public static final Type<SearchRequestPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "search_req"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SearchRequestPayload> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(256), SearchRequestPayload::query,
                ByteBufCodecs.BOOL, SearchRequestPayload::enqueueFirst,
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

    public record SyncStatePayload(
            int modeOrdinal,
            BlockPos speakerPos,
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
                return new SyncStatePayload(mode, pos, hasTrack, current, posMs, epochMs, paused, looping, globalSub, q);
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, SyncStatePayload val) {
                buf.writeVarInt(val.modeOrdinal);
                BlockPos.STREAM_CODEC.encode(buf, val.speakerPos);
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

    public record SearchResultsPayload(List<TrackInfo> results) implements CustomPacketPayload {
        public static final Type<SearchResultsPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("beatcraft", "search_res"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SearchResultsPayload> CODEC = StreamCodec.composite(
                TrackInfo.CODEC.apply(ByteBufCodecs.list(16)), SearchResultsPayload::results,
                SearchResultsPayload::new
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

        PayloadTypeRegistry.clientboundPlay().register(SyncStatePayload.TYPE, SyncStatePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SearchResultsPayload.TYPE, SearchResultsPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(OpenMenuPayload.TYPE, OpenMenuPayload.CODEC);
    }
}
