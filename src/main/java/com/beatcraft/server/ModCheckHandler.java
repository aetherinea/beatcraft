package com.beatcraft.server;

import com.beatcraft.config.ServerConfig;
import com.beatcraft.network.BeatCraftPayloads;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.resources.Identifier;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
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
    private static final String SERVER_VERSION = FabricLoader.getInstance()
            .getModContainer("beatcraft")
            .map(c -> c.getMetadata().getVersion().getFriendlyString())
            .filter(v -> !v.contains("${"))
            .orElse("1.0.10");

    private static final Identifier EARLY_CONFIG_PHASE = Identifier.fromNamespaceAndPath("beatcraft", "early_config_check");
    private static final Identifier EARLY_JOIN_PHASE = Identifier.fromNamespaceAndPath("beatcraft", "early_mod_check");
    private static final Set<UUID> MODDED_PLAYERS = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Integer> PENDING_CHECKS = new ConcurrentHashMap<>();

    private ModCheckHandler() {}

    public static void register() {
        ServerConfigurationConnectionEvents.BEFORE_CONFIGURE.addPhaseOrdering(EARLY_CONFIG_PHASE, Event.DEFAULT_PHASE);
        ServerConfigurationConnectionEvents.BEFORE_CONFIGURE.register(EARLY_CONFIG_PHASE, (handler, server) -> {
            ServerConfig cfg = ServerConfig.get();
            if (cfg.kickIfMissingMod && !ServerConfigurationNetworking.canSend(handler, BeatCraftPayloads.ConfigCheckPayload.TYPE)) {
                handler.disconnect(buildMissingModDisconnectMessage(cfg));
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(BeatCraftPayloads.ClientHelloPayload.TYPE, (payload, context) ->
                context.server().execute(() -> {
                    ServerPlayer player = context.player();
                    UUID id = player.getUUID();
                    PENDING_CHECKS.remove(id);
                    if (MODDED_PLAYERS.add(id)) {
                        ServerQueueManager.onPlayerReady(player, context.server());

                        String clientVer = payload.modVersion() != null ? payload.modVersion().trim() : "";
                        if (ServerConfig.get().checkModVersion && isClientOutdated(clientVer, SERVER_VERSION)) {
                            showUpdateDialog(player, clientVer.isEmpty() ? "unknown" : clientVer, SERVER_VERSION);
                        }
                    }
                })
        );

        ServerPlayConnectionEvents.JOIN.addPhaseOrdering(EARLY_JOIN_PHASE, Event.DEFAULT_PHASE);
        ServerPlayConnectionEvents.JOIN.register(EARLY_JOIN_PHASE, (handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            UUID id = player.getUUID();
            MODDED_PLAYERS.remove(id);

            ServerConfig cfg = ServerConfig.get();
            if (cfg.kickIfMissingMod && !ServerPlayNetworking.canSend(player, BeatCraftPayloads.SyncStatePayload.TYPE)) {
                PENDING_CHECKS.remove(id);
                handler.disconnect(buildMissingModDisconnectMessage(cfg));
                return;
            }

            PENDING_CHECKS.put(id, cfg.checkDelayTicks);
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

    private static boolean isClientOutdated(String clientVer, String serverVer) {
        if (clientVer == null || clientVer.isEmpty()) return true;
        if (clientVer.equals(serverVer)) return false;

        String cClean = clientVer.trim().replaceFirst("^[^0-9]+", "");
        String sClean = serverVer.trim().replaceFirst("^[^0-9]+", "");
        String cBase = cClean.split("-", 2)[0];
        String sBase = sClean.split("-", 2)[0];
        String[] cParts = cBase.split("[^0-9]+");
        String[] sParts = sBase.split("[^0-9]+");
        int len = Math.max(cParts.length, sParts.length);
        for (int i = 0; i < len; i++) {
            int c = (i < cParts.length && !cParts[i].isEmpty()) ? parseIntSafe(cParts[i]) : 0;
            int s = (i < sParts.length && !sParts[i].isEmpty()) ? parseIntSafe(sParts[i]) : 0;
            if (c != s) return c < s;
        }
        return cClean.contains("-") && !sClean.contains("-");
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Component buildMissingModDisconnectMessage(ServerConfig cfg) {
        return Component.literal(
                cfg.promptTitle + "\n\n"
                        + cfg.promptMessage + "\n\n"
                        + cfg.downloadButtonLabel + ":\n"
                        + cfg.downloadModsUrl
        );
    }

    private static void showInstallDialog(ServerPlayer player) {
        ServerConfig cfg = ServerConfig.get();
        showUrlDialog(player, cfg.promptTitle, cfg.promptMessage, cfg.downloadButtonLabel, cfg.downloadModsUrl);
    }

    private static void showUpdateDialog(ServerPlayer player, String clientVer, String serverVer) {
        ServerConfig cfg = ServerConfig.get();
        String msg = cfg.updatePromptMessage
                .replace("{client_version}", clientVer)
                .replace("{server_version}", serverVer);
        showUrlDialog(player, cfg.updatePromptTitle, msg, cfg.updateButtonLabel, cfg.downloadModsUrl);
    }

    private static void showUrlDialog(ServerPlayer player, String title, String message, String buttonLabel, String url) {
        try {
            URI uri = URI.create(url.trim());
            CommonDialogData common = new CommonDialogData(
                    Component.literal(title),
                    Optional.empty(),
                    true,
                    false,
                    DialogAction.CLOSE,
                    List.of(new PlainMessage(Component.literal(message), 260)),
                    List.of()
            );
            ActionButton downloadBtn = new ActionButton(
                    new CommonButtonData(Component.literal(buttonLabel), Optional.empty(), 200),
                    Optional.of(new StaticAction(new ClickEvent.OpenUrl(uri)))
            );
            Dialog dialog = new NoticeDialog(common, downloadBtn);
            player.openDialog(Holder.direct(dialog));
        } catch (Exception e) {
            player.sendSystemMessage(Component.literal(message + " -> " + url));
        }
    }
}
