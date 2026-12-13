package com.beatcraft;

import com.beatcraft.config.ServerConfig;
import com.beatcraft.network.BeatCraftPayloads;
import com.beatcraft.server.ModCheckHandler;
import com.beatcraft.server.ServerQueueManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;

public class BeatCraftMod implements ModInitializer {
    public static final String MOD_ID = "beatcraft";

    @Override
    public void onInitialize() {
        ServerConfig.load();
        BeatCraftPayloads.registerAll();
        ServerQueueManager.init();
        ServerQueueManager.registerNetworking();
        ModCheckHandler.register();

        // Shift + Right-Click any Jukebox to open it as a 3D BeatCraft Speaker
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClientSide() && hand == InteractionHand.MAIN_HAND && player.isShiftKeyDown()) {
                BlockPos pos = hitResult.getBlockPos();
                if (world.getBlockState(pos).is(Blocks.JUKEBOX) && player instanceof ServerPlayer sp) {
                    ServerPlayNetworking.send(sp, new BeatCraftPayloads.OpenMenuPayload(
                            BeatCraftPayloads.PlayMode.SPEAKER.ordinal(), pos));
                    return InteractionResult.SUCCESS;
                }
            }
            return InteractionResult.PASS;
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("music")
                        .executes(ctx -> {
                            var player = ctx.getSource().getPlayerOrException();
                            ServerPlayNetworking.send(player, new BeatCraftPayloads.OpenMenuPayload(
                                    BeatCraftPayloads.PlayMode.PERSONAL.ordinal(), BlockPos.ZERO));
                            return 1;
                        }))
        );

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ModCheckHandler.tick(server);
            ServerQueueManager.tick(server);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            ServerQueueManager.shutdown();
            ModCheckHandler.clearAll();
        });
    }
}
