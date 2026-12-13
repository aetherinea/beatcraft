package com.beatcraft.client.ui;

import com.beatcraft.client.audio.YouTubeAudioEngine;
import com.beatcraft.network.BeatCraftPayloads.*;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

import java.util.List;

public class BeatCraftScreen extends Screen {
    private PlayMode selectedMode;
    private final BlockPos speakerPos;

    private EditBox searchBox;
    private float tabSliderX = 0f;
    private boolean draggingVolume = false;
    private long lastFrameMs = Util.getMillis();

    private int panelX, panelY;
    private final int panelW = 340, panelH = 228;

    public BeatCraftScreen(PlayMode initialMode, BlockPos speakerPos) {
        super(Component.literal("BeatCraft"));
        this.selectedMode = initialMode;
        this.speakerPos = speakerPos;
    }

    @Override
    protected void init() {
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        tabSliderX = panelX + 14 + selectedMode.ordinal() * 76f;

        searchBox = new EditBox(this.font, panelX + 14, panelY + 46, panelW - 92, 18, Component.literal("Search YouTube or paste URL..."));
        searchBox.setMaxLength(256);
        searchBox.setHint(Component.literal("Search YouTube or paste URL..."));
        addRenderableWidget(searchBox);

        addRenderableWidget(Button.builder(Component.literal("Search"), b -> sendSearch(false))
                .bounds(panelX + panelW - 72, panelY + 45, 58, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Personal"), b -> selectedMode = PlayMode.PERSONAL)
                .bounds(panelX + 14, panelY + 18, 72, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Global"), b -> {
            selectedMode = PlayMode.GLOBAL;
            sendControl(ControlAction.JOIN_GLOBAL, -1);
        }).bounds(panelX + 90, panelY + 18, 72, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Speaker"), b -> selectedMode = PlayMode.SPEAKER)
                .bounds(panelX + 166, panelY + 18, 72, 18).build());

        int ctrlY = panelY + panelH - 32;
        addRenderableWidget(Button.builder(Component.literal("Play/Pause"), b -> sendControl(ControlAction.PLAY_PAUSE, -1))
                .bounds(panelX + 14, ctrlY, 68, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Skip"), b -> sendControl(ControlAction.SKIP, -1))
                .bounds(panelX + 86, ctrlY, 44, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Loop"), b -> sendControl(ControlAction.LOOP, -1))
                .bounds(panelX + 134, ctrlY, 44, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Clear"), b -> sendControl(ControlAction.CLEAR, -1))
                .bounds(panelX + 182, ctrlY, 44, 20).build());
    }

    private void sendSearch(boolean enqueueFirst) {
        String q = searchBox.getValue().trim();
        if (!q.isEmpty()) {
            ClientPlayNetworking.send(new SearchRequestPayload(q, enqueueFirst, selectedMode.ordinal(), speakerPos));
        }
    }

    private void sendControl(ControlAction action, int idx) {
        ClientPlayNetworking.send(new ControlActionPayload(action.ordinal(), selectedMode.ordinal(), idx, speakerPos));
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
        gfx.fill(0, 0, this.width, this.height, 0x880B0D14);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
        long nowMs = Util.getMillis();
        float dtSec = Math.min(0.1f, Math.max(0.001f, (nowMs - lastFrameMs) / 1000f));
        lastFrameMs = nowMs;

        float targetTabX = panelX + 14 + selectedMode.ordinal() * 76f;
        tabSliderX += (targetTabX - tabSliderX) * (1f - (float) Math.exp(-14.0 * dtSec));
        float eqPhase = (nowMs % 6283L) * 0.006f;

        gfx.fill(panelX - 1, panelY - 1, panelX + panelW + 1, panelY + panelH + 1, 0xFF3E4668);
        gfx.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xEA131622);
        gfx.fill((int) tabSliderX, panelY + 37, (int) tabSliderX + 72, panelY + 39, 0xFF6B7CFF);

        List<TrackInfo> results = YouTubeAudioEngine.getLastSearchResults();
        SyncStatePayload sync = YouTubeAudioEngine.getLatestSync();

        int listY = panelY + 72;
        if (!results.isEmpty()) {
            gfx.text(this.font, "Search Results (Click to Queue)", panelX + 14, listY, 0xFF9AA5CE);
            int rowY = listY + 12;
            for (int i = 0; i < Math.min(5, results.size()); i++) {
                TrackInfo t = results.get(i);
                boolean hovered = mouseX >= panelX + 14 && mouseX <= panelX + panelW - 14 && mouseY >= rowY && mouseY <= rowY + 16;
                gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 16, hovered ? 0xFF252B42 : 0xFF1A1E2E);
                gfx.text(this.font, fitWidth(t.title(), panelW - 40), panelX + 18, rowY + 4, 0xFFE6EAFF);
                rowY += 18;
            }
        } else if (sync != null) {
            gfx.text(this.font, "Up Next (" + sync.queue().size() + ")", panelX + 14, listY, 0xFF9AA5CE);
            int rowY = listY + 12;
            for (int i = 0; i < Math.min(5, sync.queue().size()); i++) {
                TrackInfo t = sync.queue().get(i);
                gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 16, 0xFF1A1E2E);
                gfx.text(this.font, fitWidth((i + 1) + ". " + t.title(), panelW - 40), panelX + 18, rowY + 4, 0xFFD5DCFF);
                rowY += 18;
            }
        }

        int npY = panelY + panelH - 58;
        gfx.fill(panelX + 14, npY, panelX + panelW - 14, npY + 20, 0xFF1B2033);
        String status = YouTubeAudioEngine.getStatusText();
        String nowTitle = (sync != null && sync.hasTrack())
                ? fitWidth((status.isEmpty() ? "" : "[" + status + "] ") + sync.currentTrack().title(), panelW - 72)
                : "Nothing playing";
        gfx.text(this.font, nowTitle, panelX + 38, npY + 6, 0xFFFFFFFF);

        boolean playing = sync != null && sync.hasTrack() && !sync.paused();
        for (int b = 0; b < 5; b++) {
            int bh = playing ? 3 + (int) ((Math.sin(eqPhase + b * 1.1) + 1.0) * 5.0) : 2;
            int bx = panelX + 18 + b * 3;
            gfx.fill(bx, npY + 15 - bh, bx + 2, npY + 15, 0xFF6B7CFF);
        }

        int volX = panelX + 234;
        int volY = panelY + panelH - 24;
        int volW = 90;
        gfx.fill(volX, volY, volX + volW, volY + 4, 0xFF2B324A);
        int fillW = (int) (volW * YouTubeAudioEngine.getVolume());
        gfx.fill(volX, volY, volX + fillW, volY + 4, 0xFF6B7CFF);
        gfx.text(this.font, "Vol " + (int) (YouTubeAudioEngine.getVolume() * 100) + "%", volX, volY - 11, 0xFF9AA5CE);

        super.extractRenderState(gfx, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            double mouseX = event.x(), mouseY = event.y();
            List<TrackInfo> results = YouTubeAudioEngine.getLastSearchResults();
            int rowY = panelY + 84;
            for (int i = 0; i < Math.min(5, results.size()); i++) {
                if (mouseX >= panelX + 14 && mouseX <= panelX + panelW - 14 && mouseY >= rowY && mouseY <= rowY + 16) {
                    TrackInfo t = results.get(i);
                    ClientPlayNetworking.send(new SearchRequestPayload("https://www.youtube.com/watch?v=" + t.videoId(), true, selectedMode.ordinal(), speakerPos));
                    YouTubeAudioEngine.setSearchResults(List.of());
                    return true;
                }
                rowY += 18;
            }
            int volX = panelX + 234, volY = panelY + panelH - 28;
            if (mouseX >= volX && mouseX <= volX + 90 && mouseY >= volY && mouseY <= volY + 14) {
                draggingVolume = true;
                YouTubeAudioEngine.setVolume((float) (mouseX - volX) / 90f);
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingVolume && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            int volX = panelX + 234;
            YouTubeAudioEngine.setVolume((float) (event.x() - volX) / 90f);
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingVolume = false;
        return super.mouseReleased(event);
    }

    private String fitWidth(String s, int maxPx) {
        if (s == null || s.isEmpty()) return "";
        if (this.font.width(s) <= maxPx) return s;
        return this.font.plainSubstrByWidth(s, Math.max(8, maxPx - this.font.width("..."))) + "...";
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
