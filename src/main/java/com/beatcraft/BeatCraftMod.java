package com.beatcraft;

import com.beatcraft.config.ServerConfig;
import com.beatcraft.network.BeatCraftPayloads;
import com.beatcraft.server.ModCheckHandler;
import com.beatcraft.server.ServerQueueManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

public class BeatCraftMod implements ModInitializer {
    public static final String MOD_ID = "beatcraft";

    @Override
    public void onInitialize() {
        ServerConfig.load();
        BeatCraftPayloads.registerAll();
        ServerQueueManager.registerNetworking();
        ModCheckHandler.register();

        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            ServerConfig.load();
            ServerQueueManager.init(server);
        });
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) ->
                ServerQueueManager.onPlayerChangeWorld(player, destination.getServer())
        );

        // Right-click any Jukebox to open the dedicated Jukebox Speaker menu
        // (If holding a vanilla music disc without sneaking, let vanilla Jukebox handle it)
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClientSide() && hand == InteractionHand.MAIN_HAND) {
                BlockPos pos = hitResult.getBlockPos();
                if (world.getBlockState(pos).is(Blocks.JUKEBOX) && player instanceof ServerPlayer sp && !sp.isSpectator()) {
                    ItemStack held = player.getItemInHand(hand);
                    if (held.has(DataComponents.JUKEBOX_PLAYABLE) && !player.isShiftKeyDown()) {
                        return InteractionResult.PASS;
                    }
                    if (player.isShiftKeyDown() && !held.isEmpty()) {
                        return InteractionResult.PASS;
                    }
                    if (!ModCheckHandler.isModded(sp.getUUID())) {
                        sp.sendSystemMessage(Component.literal("[BeatCraft] Install the BeatCraft mod to use Jukebox Speakers."));
                        return InteractionResult.PASS;
                    }
                    ServerQueueManager.syncSpeakerToPlayer(sp, pos);
                    ServerPlayNetworking.send(sp, new BeatCraftPayloads.OpenMenuPayload(
                            BeatCraftPayloads.PlayMode.SPEAKER.ordinal(), pos));
                    return InteractionResult.SUCCESS;
                }
            }
            return InteractionResult.PASS;
        });

        // Breaking a Jukebox immediately stops its music for all nearby players
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            if (!world.isClientSide() && state.is(Blocks.JUKEBOX) && world.getServer() != null) {
                ServerQueueManager.onSpeakerBroken(world.dimension(), pos, world.getServer());
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("music")
                        .executes(ctx -> {
                            var player = ctx.getSource().getPlayerOrException();
                            if (!ModCheckHandler.isModded(player.getUUID())) {
                                player.sendSystemMessage(Component.literal("[BeatCraft] Install the BeatCraft mod to open the music menu."));
                                return 0;
                            }
                            ServerPlayNetworking.send(player, new BeatCraftPayloads.OpenMenuPayload(
                                    BeatCraftPayloads.PlayMode.PERSONAL.ordinal(), BlockPos.ZERO));
                            return 1;
                        }))
        );

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ModCheckHandler.tick(server);
            ServerQueueManager.tick(server);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> ServerQueueManager.shutdown());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ModCheckHandler.clearAll());
    }
}
