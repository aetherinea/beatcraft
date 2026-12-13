package com.beatcraft.client;

import com.beatcraft.client.audio.YouTubeAudioEngine;
import com.beatcraft.client.ui.BeatCraftScreen;
import com.beatcraft.client.ui.NowPlayingHud;
import com.beatcraft.network.BeatCraftPayloads.*;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import org.lwjgl.glfw.GLFW;

public class BeatCraftClient implements ClientModInitializer {
    private static KeyMapping openMenuKey;

    @Override
    public void onInitializeClient() {
        YouTubeAudioEngine.init();

        openMenuKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.beatcraft.open_menu",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_M,
                "category.beatcraft"
        ));

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                ClientPlayNetworking.send(new ClientHelloPayload("1.0.0"))
        );

        ClientPlayNetworking.registerGlobalReceiver(SyncStatePayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.applySync(payload))
        );

        ClientPlayNetworking.registerGlobalReceiver(SearchResultsPayload.TYPE, (payload, context) ->
                context.client().execute(() -> YouTubeAudioEngine.setSearchResults(payload.results()))
        );

        ClientPlayNetworking.registerGlobalReceiver(OpenMenuPayload.TYPE, (payload, context) ->
                context.client().execute(() -> context.client().setScreen(
                        new BeatCraftScreen(PlayMode.values()[payload.modeOrdinal()], payload.speakerPos())
                ))
        );

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            YouTubeAudioEngine.updateSpatialPosition();
            while (openMenuKey.consumeClick()) {
                client.setScreen(new BeatCraftScreen(PlayMode.PERSONAL, BlockPos.ZERO));
            }
        });

        HudRenderCallback.EVENT.register((gfx, tickCounter) ->
                NowPlayingHud.render(gfx, tickCounter.getGameTimeDeltaPartialTick(true))
        );
    }
}
