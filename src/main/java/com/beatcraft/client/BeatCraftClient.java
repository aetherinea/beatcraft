package com.beatcraft.client;

import com.beatcraft.client.audio.YouTubeAudioEngine;
import com.beatcraft.client.ui.BeatCraftScreen;
import com.beatcraft.client.ui.NowPlayingHud;
import com.beatcraft.network.BeatCraftPayloads.*;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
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

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                ClientPlayNetworking.send(new ClientHelloPayload("0.2.0"))
        );

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
                YouTubeAudioEngine.stopPlayback()
        );

        ClientLifecycleEvents.CLIENT_STOPPING.register(client ->
                YouTubeAudioEngine.shutdown()
        );

        ClientPlayNetworking.registerGlobalReceiver(SyncStatePayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.applySync(payload))
        );

        ClientPlayNetworking.registerGlobalReceiver(SearchResultsPayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.setSearchResults(payload.results()))
        );

        ClientPlayNetworking.registerGlobalReceiver(OpenMenuPayload.TYPE, (payload, context) ->
                context.client().execute(() -> {
                    int idx = Math.clamp(payload.modeOrdinal(), 0, PlayMode.values().length - 1);
                    context.client().gui.setScreen(new BeatCraftScreen(PlayMode.values()[idx], payload.speakerPos()));
                })
        );

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            YouTubeAudioEngine.tickClient();
            while (openMenuKey.consumeClick()) {
                client.gui.setScreen(new BeatCraftScreen(PlayMode.PERSONAL, BlockPos.ZERO));
            }
        });

        HudElementRegistry.attachElementAfter(
                VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("beatcraft", "now_playing"),
                (gfx, tickCounter) -> NowPlayingHud.render(gfx, tickCounter.getGameTimeDeltaPartialTick(true))
        );
    }
}
