package com.beatcraft.server;

import com.beatcraft.config.ServerConfig;
import com.beatcraft.network.BeatCraftPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.action.StaticAction;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.level.ServerPlayer;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ModCheckHandler {
    private static final Set<UUID> MODDED_PLAYERS = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Integer> PENDING_CHECKS = new ConcurrentHashMap<>();

    private ModCheckHandler() {}

    public static void register() {
        ServerPlayNetworking.registerGlobalReceiver(BeatCraftPayloads.ClientHelloPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    UUID id = context.player().getUUID();
                    MODDED_PLAYERS.add(id);
                    PENDING_CHECKS.remove(id);
                    ServerQueueManager.onPlayerReady(context.player(), context.server());
                })
        );

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            UUID id = handler.getPlayer().getUUID();
            MODDED_PLAYERS.remove(id);
            PENDING_CHECKS.put(id, ServerConfig.get().checkDelayTicks);
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUUID();
            MODDED_PLAYERS.remove(id);
            PENDING_CHECKS.remove(id);
            ServerQueueManager.onPlayerDisconnect(id, server);
        });
    }

    public static boolean isModded(UUID playerId) {
        return MODDED_PLAYERS.contains(playerId);
    }

    public static void clearAll() {
        MODDED_PLAYERS.clear();
        PENDING_CHECKS.clear();
    }

    public static void tick(MinecraftServer server) {
        if (PENDING_CHECKS.isEmpty()) return;
        for (var entry : PENDING_CHECKS.entrySet()) {
            int left = entry.getValue() - 1;
            if (left <= 0) {
                PENDING_CHECKS.remove(entry.getKey());
                if (!MODDED_PLAYERS.contains(entry.getKey())) {
                    ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
                    if (player != null) {
                        showInstallDialog(player);
                    }
                }
            } else {
                entry.setValue(left);
            }
        }
    }

    private static void showInstallDialog(ServerPlayer player) {
        ServerConfig cfg = ServerConfig.get();
        try {
            URI uri = URI.create(cfg.downloadModsUrl);
            CommonDialogData common = new CommonDialogData(
                    Component.literal(cfg.promptTitle),
                    Optional.empty(),
                    true,
                    false,
                    DialogAction.CLOSE,
                    List.of(new PlainMessage(Component.literal(cfg.promptMessage), 260)),
                    List.of()
            );
            ActionButton downloadBtn = new ActionButton(
                    new CommonButtonData(Component.literal(cfg.downloadButtonLabel), Optional.empty(), 200),
                    Optional.of(new StaticAction(new ClickEvent.OpenUrl(uri)))
            );
            Dialog dialog = new NoticeDialog(common, downloadBtn);
            player.openDialog(Holder.direct(dialog));
        } catch (Exception e) {
            player.sendSystemMessage(Component.literal(cfg.promptMessage + " -> " + cfg.downloadModsUrl));
        }
    }
}
