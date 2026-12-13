package com.beatcraft.client.ui;

import com.beatcraft.client.audio.YouTubeAudioEngine;
import com.beatcraft.network.BeatCraftPayloads.PlayMode;
import com.beatcraft.network.BeatCraftPayloads.SyncStatePayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Util;

public final class NowPlayingHud {
    private NowPlayingHud() {}

    public static void render(GuiGraphicsExtractor gfx, float delta) {
        SyncStatePayload sync = YouTubeAudioEngine.getPrimaryPlayingSync();
        if (sync == null || !sync.hasTrack() || sync.paused()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() instanceof BeatCraftScreen || mc.gui.screen() instanceof SpeakerScreen) return;

        float eqPhase = (Util.getMillis() % 6283L) * 0.006f;
        int x = 10, y = 10, w = 168, h = 24;
        gfx.fill(x, y, x + w, y + h, 0xCC131622);
        gfx.fill(x, y + h - 2, x + w, y + h, 0xFF6B7CFF);

        for (int b = 0; b < 4; b++) {
            int bh = 3 + (int) ((Math.sin(eqPhase + b * 1.2) + 1.0) * 4.5);
            gfx.fill(x + 6 + b * 3, y + 16 - bh, x + 8 + b * 3, y + 16, 0xFF6B7CFF);
        }

        int activeCount = YouTubeAudioEngine.getActiveChannelCount();
        PlayMode mode = PlayMode.values()[Math.clamp(sync.modeOrdinal(), 0, PlayMode.values().length - 1)];
        String tag = (activeCount > 1 || mode == PlayMode.SPEAKER)
                ? switch (mode) {
                    case PERSONAL -> "[P] ";
                    case GLOBAL -> "[G] ";
                    case JAM -> "[J] ";
                    case SPEAKER -> "[S] ";
                }
                : "";
        String title = tag + sync.currentTrack().title() + (activeCount > 1 ? " (+" + (activeCount - 1) + ")" : "");
        int maxPx = w - 28;
        if (mc.font.width(title) > maxPx) {
            title = mc.font.plainSubstrByWidth(title, maxPx - mc.font.width("...")) + "...";
        }
        gfx.text(mc.font, title, x + 22, y + 7, 0xFFFFFFFF);
    }
}
