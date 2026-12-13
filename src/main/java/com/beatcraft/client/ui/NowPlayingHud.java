package com.beatcraft.client.ui;

import com.beatcraft.client.audio.YouTubeAudioEngine;
import com.beatcraft.network.BeatCraftPayloads.SyncStatePayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

public final class NowPlayingHud {
    private static float eqPhase = 0f;

    private NowPlayingHud() {}

    public static void render(GuiGraphics gfx, float delta) {
        SyncStatePayload sync = YouTubeAudioEngine.getLatestSync();
        if (sync == null || !sync.hasTrack() || sync.paused()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof BeatCraftScreen) return;

        eqPhase += delta * 0.25f;
        int x = 10, y = 10, w = 165, h = 24;
        gfx.fill(x, y, x + w, y + h, 0xCC131622);
        gfx.fill(x, y + h - 2, x + w, y + h, 0xFF6B7CFF);

        for (int b = 0; b < 4; b++) {
            int bh = 3 + (int) ((Math.sin(eqPhase + b * 1.2) + 1.0) * 4.5);
            gfx.fill(x + 6 + b * 3, y + 16 - bh, x + 8 + b * 3, y + 16, 0xFF6B7CFF);
        }

        String title = sync.currentTrack().title();
        if (title.length() > 22) title = title.substring(0, 19) + "...";
        gfx.drawString(mc.font, title, x + 22, y + 7, 0xFFFFFFFF);
    }
}
