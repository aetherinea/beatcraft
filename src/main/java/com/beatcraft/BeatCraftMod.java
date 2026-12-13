package com.beatcraft;

import com.beatcraft.block.SpeakerBlock;
import com.beatcraft.config.ServerConfig;
import com.beatcraft.network.BeatCraftPayloads;
import com.beatcraft.server.ModCheckHandler;
import com.beatcraft.server.ServerQueueManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;

public class BeatCraftMod implements ModInitializer {
    public static final String MOD_ID = "beatcraft";

    public static final ResourceKey<Block> SPEAKER_KEY = ResourceKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(MOD_ID, "speaker"));
    public static final ResourceKey<Item> SPEAKER_ITEM_KEY = ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(MOD_ID, "speaker"));

    public static final Block SPEAKER_BLOCK = Registry.register(
            BuiltInRegistries.BLOCK,
            SPEAKER_KEY,
            new SpeakerBlock(BlockBehaviour.Properties.of().setId(SPEAKER_KEY).strength(2.0f).sound(SoundType.METAL))
    );

    public static final Item SPEAKER_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            SPEAKER_ITEM_KEY,
            new BlockItem(SPEAKER_BLOCK, new Item.Properties().setId(SPEAKER_ITEM_KEY).useBlockDescriptionPrefix())
    );

    @Override
    public void onInitialize() {
        ServerConfig.load();
        BeatCraftPayloads.registerAll();
        ServerQueueManager.init();
        ServerQueueManager.registerNetworking();
        ModCheckHandler.register();

        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS)
                .register(output -> output.accept(SPEAKER_ITEM));

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("music")
                        .executes(ctx -> {
                            var player = ctx.getSource().getPlayerOrException();
                            ServerPlayNetworking.send(player, new BeatCraftPayloads.OpenMenuPayload(BeatCraftPayloads.PlayMode.PERSONAL.ordinal(), BlockPos.ZERO));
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
