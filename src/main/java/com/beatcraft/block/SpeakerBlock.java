package com.beatcraft.block;

import com.beatcraft.network.BeatCraftPayloads;
import com.beatcraft.server.ServerQueueManager;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

public class SpeakerBlock extends Block {
    public SpeakerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!level.isClientSide() && player instanceof ServerPlayer sp) {
            ServerPlayNetworking.send(sp, new BeatCraftPayloads.OpenMenuPayload(BeatCraftPayloads.PlayMode.SPEAKER.ordinal(), pos));
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (level instanceof ServerLevel sl) {
            ServerQueueManager.removeSpeaker(sl.dimension(), pos, sl.getServer());
        }
        return super.playerWillDestroy(level, pos, state, player);
    }
}
