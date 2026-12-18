package com.beatcraft.client;

import com.beatcraft.client.audio.YouTubeAudioEngine;
import com.beatcraft.client.ui.BeatCraftScreen;
import com.beatcraft.client.ui.NowPlayingHud;
import com.beatcraft.client.ui.SpeakerScreen;
import com.beatcraft.network.BeatCraftPayloads.*;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

public class BeatCraftClient implements ClientModInitializer {
    private static final KeyMapping.Category CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("beatcraft", "beatcraft"));
    private static KeyMapping openMenuKey;

    @Override
    public void onInitializeClient() {
        YouTubeAudioEngine.init();

        openMenuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.beatcraft.open_menu",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_M,
                CATEGORY
        ));

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (ClientPlayNetworking.canSend(ClientHelloPayload.TYPE)) {
                String ver = FabricLoader.getInstance().getModContainer("beatcraft")
                        .map(c -> c.getMetadata().getVersion().getFriendlyString())
                        .filter(v -> !v.contains("${"))
                        .orElse("1.0.11");
                ClientPlayNetworking.send(new ClientHelloPayload(ver));
            }
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
                client.execute(YouTubeAudioEngine::stopPlayback)
        );

        ClientLifecycleEvents.CLIENT_STOPPING.register(client ->
                YouTubeAudioEngine.shutdown()
        );

        ClientConfigurationNetworking.registerGlobalReceiver(ConfigCheckPayload.TYPE, (payload, context) -> {});

        ClientPlayNetworking.registerGlobalReceiver(SyncStatePayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.applySync(payload))
        );

        ClientPlayNetworking.registerGlobalReceiver(JamStatePayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.setLatestJamState(payload))
        );

        ClientPlayNetworking.registerGlobalReceiver(SearchResultsPayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.setSearchResults(payload.results()))
        );

        ClientPlayNetworking.registerGlobalReceiver(PlaylistListPayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.setLatestPlaylists(payload.playlists()))
        );

        ClientPlayNetworking.registerGlobalReceiver(PlaylistDetailPayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.setLatestPlaylistDetail(payload))
        );

        ClientPlayNetworking.registerGlobalReceiver(OpenMenuPayload.TYPE, (payload, context) ->
                context.client().execute(() -> {
                    int idx = Math.clamp(payload.modeOrdinal(), 0, PlayMode.values().length - 1);
                    PlayMode mode = PlayMode.values()[idx];
                    if (mode == PlayMode.SPEAKER) {
                        context.client().gui.setScreen(new SpeakerScreen(payload.speakerPos()));
                    } else {
                        context.client().gui.setScreen(new BeatCraftScreen(mode));
                    }
                })
        );

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            YouTubeAudioEngine.tickClient();
            if (openMenuKey.consumeClick()) {
                while (openMenuKey.consumeClick()) {}
                if (client.player != null && ClientPlayNetworking.canSend(SearchRequestPayload.TYPE)) {
                    SyncStatePayload mainSync = YouTubeAudioEngine.getMainSync();
                    PlayMode initial = PlayMode.PERSONAL;
                    if (mainSync != null) {
                        int idx = Math.clamp(mainSync.modeOrdinal(), 0, PlayMode.values().length - 1);
                        PlayMode m = PlayMode.values()[idx];
                        if (m != PlayMode.SPEAKER) initial = m;
                    }
                    client.gui.setScreen(new BeatCraftScreen(initial));
                }
            }
        });

        HudElementRegistry.attachElementAfter(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("beatcraft", "now_playing"),
                (gfx, tickCounter) -> NowPlayingHud.render(gfx, tickCounter.getGameTimeDeltaPartialTick(true))
        );
    }
}
