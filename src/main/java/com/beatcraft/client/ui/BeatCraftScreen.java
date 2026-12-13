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
import java.util.UUID;

public class BeatCraftScreen extends Screen {
    private static final UUID ZERO_UUID = new UUID(0L, 0L);
    private static final TrackInfo EMPTY_TRACK = new TrackInfo("", "", "", 0L);

    private PlayMode selectedMode;
    private boolean initialized = false;
    private boolean viewingPlaylists = false;
    private String editingPlaylistName = null;
    private int playlistScroll = 0;
    private EditBox searchBox;
    private Button muteButton;
    private Button globalButton;
    private Button playlistsButton;
    private Button searchButton, playPauseButton, skipButton, loopButton, shuffleButton, clearButton;
    private float tabSliderX = 0f;
    private float tabSliderW = 58f;
    private boolean draggingVolume = false;
    private long lastFrameMs = Util.getMillis();

    private int panelX, panelY;
    private final int panelW = 360, panelH = 246;

    public BeatCraftScreen(PlayMode initialMode) {
        super(Component.literal("BeatCraft"));
        this.selectedMode = (initialMode == PlayMode.SPEAKER) ? PlayMode.PERSONAL : initialMode;
    }

    @Override
    protected void init() {
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        String prevQuery = (searchBox != null) ? searchBox.getValue() : "";
        if (!initialized) {
            YouTubeAudioEngine.setSearchResults(List.of());
            tabSliderX = getTabX(selectedMode, viewingPlaylists);
            tabSliderW = getTabW(selectedMode, viewingPlaylists);
        }

        // Top Tabs: Personal, Global, Jam, Playlists
        addRenderableWidget(Button.builder(Component.literal("Personal"), b -> switchTab(PlayMode.PERSONAL))
                .bounds(panelX + 14, panelY + 14, 58, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Global"), b -> switchTab(PlayMode.GLOBAL))
                .bounds(panelX + 75, panelY + 14, 50, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Jam"), b -> switchTab(PlayMode.JAM))
                .bounds(panelX + 128, panelY + 14, 40, 18).build());
        playlistsButton = addRenderableWidget(Button.builder(Component.literal("Playlists"), b -> {
            viewingPlaylists = !viewingPlaylists;
            if (!viewingPlaylists) editingPlaylistName = null;
            YouTubeAudioEngine.setSearchResults(List.of());
            if (viewingPlaylists) {
                sendPlaylist(PlaylistAction.REQUEST_LIST, "", -1, EMPTY_TRACK);
            }
        }).bounds(panelX + 171, panelY + 14, 62, 18).build());

        // Tune In / Leave button on right for Global
        globalButton = addRenderableWidget(Button.builder(
                Component.literal(YouTubeAudioEngine.isGlobalSubscribed() ? "Leave Global" : "Listen Global"),
                b -> {
                    boolean isGlobal = YouTubeAudioEngine.isGlobalSubscribed();
                    sendControl(isGlobal ? ControlAction.LEAVE_GLOBAL : ControlAction.JOIN_GLOBAL, PlayMode.GLOBAL, -1);
                }).bounds(panelX + 262, panelY + 14, 84, 18).build());

        searchBox = new EditBox(this.font, panelX + 14, panelY + 42, panelW - 92, 18, Component.literal("Search YouTube or paste URL..."));
        searchBox.setMaxLength(256);
        searchBox.setHint(Component.literal("Search YouTube or paste URL..."));
        searchBox.setValue(prevQuery);
        addRenderableWidget(searchBox);

        searchButton = addRenderableWidget(Button.builder(Component.literal("Search"), b -> sendSearch())
                .bounds(panelX + panelW - 72, panelY + 41, 58, 20).build());

        int ctrlY = panelY + panelH - 30;
        playPauseButton = addRenderableWidget(Button.builder(Component.literal("Play/Pause"), b -> sendControl(ControlAction.PLAY_PAUSE, selectedMode, -1))
                .bounds(panelX + 14, ctrlY, 54, 20).build());
        skipButton = addRenderableWidget(Button.builder(Component.literal("Skip"), b -> sendControl(ControlAction.SKIP, selectedMode, -1))
                .bounds(panelX + 70, ctrlY, 28, 20).build());
        loopButton = addRenderableWidget(Button.builder(Component.literal("Loop:Off"), b -> sendControl(ControlAction.LOOP, selectedMode, -1))
                .bounds(panelX + 100, ctrlY, 50, 20).build());
        shuffleButton = addRenderableWidget(Button.builder(Component.literal("Shuf"), b -> sendControl(ControlAction.SHUFFLE, selectedMode, -1))
                .bounds(panelX + 152, ctrlY, 28, 20).build());
        clearButton = addRenderableWidget(Button.builder(Component.literal("Clear"), b -> sendControl(ControlAction.CLEAR, selectedMode, -1))
                .bounds(panelX + 182, ctrlY, 30, 20).build());
        muteButton = addRenderableWidget(Button.builder(Component.literal(YouTubeAudioEngine.isMuted(selectedMode, BlockPos.ZERO) ? "Unm" : "Mute"), b -> {
            YouTubeAudioEngine.toggleMute(selectedMode, BlockPos.ZERO);
            b.setMessage(Component.literal(YouTubeAudioEngine.isMuted(selectedMode, BlockPos.ZERO) ? "Unm" : "Mute"));
        }).bounds(panelX + 214, ctrlY, 30, 20).build());

        if (!initialized) {
            initialized = true;
            sendControl(ControlAction.REQUEST_SYNC, selectedMode, -1);
            ClientPlayNetworking.send(new JamActionPayload(JamAction.REQUEST_LIST.ordinal(), ZERO_UUID, ""));
            sendPlaylist(PlaylistAction.REQUEST_LIST, "", -1, EMPTY_TRACK);
        }
    }

    private float getTabX(PlayMode mode, boolean playlists) {
        if (playlists) return panelX + 171f;
        return switch (mode) {
            case PERSONAL -> panelX + 14f;
            case GLOBAL -> panelX + 75f;
            case JAM -> panelX + 128f;
            default -> panelX + 14f;
        };
    }

    private float getTabW(PlayMode mode, boolean playlists) {
        if (playlists) return 62f;
        return switch (mode) {
            case PERSONAL -> 58f;
            case GLOBAL -> 50f;
            case JAM -> 40f;
            default -> 58f;
        };
    }

    private void switchTab(PlayMode mode) {
        selectedMode = mode;
        viewingPlaylists = false;
        editingPlaylistName = null;
        if (muteButton != null) {
            muteButton.setMessage(Component.literal(YouTubeAudioEngine.isMuted(selectedMode, BlockPos.ZERO) ? "Unm" : "Mute"));
        }
        YouTubeAudioEngine.setSearchResults(List.of());
        sendControl(ControlAction.REQUEST_SYNC, mode, -1);
        if (mode == PlayMode.JAM) {
            ClientPlayNetworking.send(new JamActionPayload(JamAction.REQUEST_LIST.ordinal(), ZERO_UUID, ""));
        }
    }

    private void sendSearch() {
        JamStatePayload jam = YouTubeAudioEngine.getLatestJamState();
        boolean jamBlocked = (selectedMode == PlayMode.JAM && (jam == null || !jam.inSession()));
        if (jamBlocked && !(viewingPlaylists && editingPlaylistName != null)) return;
        String q = searchBox.getValue().trim();
        if (!q.isEmpty()) {
            if (editingPlaylistName == null) {
                viewingPlaylists = false;
            }
            ClientPlayNetworking.send(new SearchRequestPayload(q, false, false, selectedMode.ordinal(), BlockPos.ZERO));
        }
    }

    private void sendControl(ControlAction action, PlayMode mode, int idx) {
        ClientPlayNetworking.send(new ControlActionPayload(action.ordinal(), mode.ordinal(), idx, BlockPos.ZERO));
    }

    private void sendPlaylist(PlaylistAction action, String name, int idx, TrackInfo track) {
        ClientPlayNetworking.send(new PlaylistActionPayload(action.ordinal(), selectedMode.ordinal(), BlockPos.ZERO, name, idx, track));
    }

    private static String loopButtonLabel(SyncStatePayload sync) {
        if (sync == null) return "Loop:Off";
        return switch (sync.loopMode()) {
            case SONG -> "Loop:1";
            case QUEUE -> "Loop:Q";
            default -> "Loop:Off";
        };
    }

    private static String loopTag(SyncStatePayload sync) {
        if (sync == null) return "";
        return switch (sync.loopMode()) {
            case SONG -> " [LOOP: SONG]";
            case QUEUE -> " [LOOP: QUEUE]";
            default -> "";
        };
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
        gfx.fill(0, 0, this.width, this.height, 0x880B0D14);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
        if (globalButton != null) {
            globalButton.setMessage(Component.literal(YouTubeAudioEngine.isGlobalSubscribed() ? "Leave Global" : "Listen Global"));
        }
        long nowMs = Util.getMillis();
        float dtSec = Math.min(0.1f, Math.max(0.001f, (nowMs - lastFrameMs) / 1000f));
        lastFrameMs = nowMs;

        float targetTabX = getTabX(selectedMode, viewingPlaylists);
        float targetTabW = getTabW(selectedMode, viewingPlaylists);
        float lerp = 1f - (float) Math.exp(-14.0 * dtSec);
        tabSliderX += (targetTabX - tabSliderX) * lerp;
        tabSliderW += (targetTabW - tabSliderW) * lerp;
        float eqPhase = (nowMs % 6283L) * 0.006f;

        gfx.fill(panelX - 1, panelY - 1, panelX + panelW + 1, panelY + panelH + 1, 0xFF3E4668);
        gfx.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xEA131622);
        gfx.fill((int) tabSliderX, panelY + 33, (int) (tabSliderX + tabSliderW), panelY + 35, 0xFF6B7CFF);

        List<TrackInfo> results = YouTubeAudioEngine.getLastSearchResults();
        SyncStatePayload tabSync = YouTubeAudioEngine.getViewSync(selectedMode);
        SyncStatePayload activeSync = YouTubeAudioEngine.getMainSync();
        JamStatePayload jam = YouTubeAudioEngine.getLatestJamState();
        boolean controlsEnabled = !(selectedMode == PlayMode.JAM && (jam == null || !jam.inSession()));
        boolean canSearch = controlsEnabled || (viewingPlaylists && editingPlaylistName != null);
        if (searchButton != null) searchButton.active = canSearch;
        if (searchBox != null) searchBox.setEditable(canSearch || viewingPlaylists);
        if (playPauseButton != null) playPauseButton.active = controlsEnabled;
        if (skipButton != null) skipButton.active = controlsEnabled;
        if (loopButton != null) {
            loopButton.active = controlsEnabled;
            loopButton.setMessage(Component.literal(loopButtonLabel(tabSync)));
        }
        if (shuffleButton != null) shuffleButton.active = controlsEnabled;
        if (clearButton != null) clearButton.active = controlsEnabled;
        if (muteButton != null) muteButton.active = controlsEnabled;

        int listY = panelY + 68;
        int npY = panelY + panelH - 56;
        boolean showPlaylistAddResults = viewingPlaylists && editingPlaylistName != null && !results.isEmpty();
        if (showPlaylistAddResults) {
            gfx.text(this.font, fitWidth("Add to: " + editingPlaylistName, panelW - 84), panelX + 14, listY, 0xFF9AE6B4);
            gfx.fill(panelX + panelW - 58, listY - 1, panelX + panelW - 14, listY + 10, 0xFF2B3554);
            gfx.text(this.font, "Done", panelX + panelW - 47, listY + 1, 0xFFFFFFFF);
            int rowY = listY + 12;
            for (int i = 0; i < Math.min(5, results.size()); i++) {
                TrackInfo t = results.get(i);
                gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1A1E2E);
                gfx.text(this.font, fitWidth(t.title(), panelW - 88), panelX + 18, rowY + 4, 0xFFE6EAFF);
                gfx.fill(panelX + panelW - 60, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF2E6B4F);
                gfx.text(this.font, "+ Add", panelX + panelW - 51, rowY + 4, 0xFFFFFFFF);
                rowY += 19;
            }
        } else if (!results.isEmpty() && controlsEnabled) {
            gfx.text(this.font, "Search Results  (Play = Now, +Q = Add to Queue)", panelX + 14, listY, 0xFF9AA5CE);
            int rowY = listY + 12;
            for (int i = 0; i < Math.min(5, results.size()); i++) {
                TrackInfo t = results.get(i);
                gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1A1E2E);
                gfx.text(this.font, fitWidth(t.title(), panelW - 110), panelX + 18, rowY + 4, 0xFFE6EAFF);
                gfx.fill(panelX + panelW - 86, rowY + 1, panelX + panelW - 50, rowY + 16, 0xFF3B4CCA);
                gfx.text(this.font, "Play", panelX + panelW - 78, rowY + 4, 0xFFFFFFFF);
                gfx.fill(panelX + panelW - 46, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF2B3554);
                gfx.text(this.font, "+Q", panelX + panelW - 37, rowY + 4, 0xFFD5DCFF);
                rowY += 19;
            }
        } else if (viewingPlaylists) {
            if (editingPlaylistName != null) {
                renderPlaylistDetailBody(gfx, activeSync, tabSync, listY, controlsEnabled);
            } else {
                renderPlaylistsBody(gfx, listY, controlsEnabled);
            }
        } else if (selectedMode == PlayMode.JAM) {
            renderJamBody(gfx, jam, tabSync, listY, npY);
        } else {
            renderQueueBody(gfx, tabSync, listY, npY);
        }

        // Now Playing bar (always shows currently playing audio across modes)
        gfx.fill(panelX + 14, npY, panelX + panelW - 14, npY + 20, 0xFF1B2033);
        PlayMode activeMode = activeSync != null
                ? PlayMode.values()[Math.clamp(activeSync.modeOrdinal(), 0, PlayMode.values().length - 1)]
                : PlayMode.PERSONAL;
        boolean mainMuted = activeSync != null && activeSync.hasTrack() && YouTubeAudioEngine.isMuted(activeMode, BlockPos.ZERO);
        String status = YouTubeAudioEngine.getStatusText();
        String muteTag = mainMuted ? "[MUTED] " : "";
        String nowTitle = (activeSync != null && activeSync.hasTrack())
                ? fitWidth(muteTag + (status.isEmpty() ? "" : "[" + status + "] ") + activeSync.currentTrack().title(), panelW - 88)
                : "Nothing playing";
        gfx.text(this.font, nowTitle, panelX + 38, npY + 6, 0xFFFFFFFF);

        boolean playing = activeSync != null && activeSync.hasTrack() && !activeSync.paused() && !mainMuted;
        for (int b = 0; b < 5; b++) {
            int bh = playing ? 3 + (int) ((Math.sin(eqPhase + b * 1.1) + 1.0) * 5.0) : 2;
            int bx = panelX + 18 + b * 3;
            gfx.fill(bx, npY + 15 - bh, bx + 2, npY + 15, 0xFF6B7CFF);
        }

        int volX = panelX + 248;
        int volY = panelY + panelH - 22;
        int volW = 96;
        gfx.fill(volX, volY, volX + volW, volY + 4, 0xFF2B324A);
        int fillW = (int) (volW * YouTubeAudioEngine.getVolume());
        gfx.fill(volX, volY, volX + fillW, volY + 4, 0xFF6B7CFF);
        gfx.text(this.font, "Vol " + (int) (YouTubeAudioEngine.getVolume() * 100) + "%", volX, volY - 11, 0xFF9AA5CE);

        super.extractRenderState(gfx, mouseX, mouseY, delta);
    }

    private void renderPlaylistsBody(GuiGraphicsExtractor gfx, int listY, boolean controlsEnabled) {
        gfx.text(this.font, "Playlists (Target: " + selectedMode.name() + " - click row to edit)", panelX + 14, listY, 0xFF9AA5CE);
        gfx.fill(panelX + 14, listY + 12, panelX + 100, listY + 29, controlsEnabled ? 0xFF2E6B4F : 0xFF2A2F3D);
        gfx.text(this.font, "+ Save Queue", panelX + 21, listY + 16, controlsEnabled ? 0xFFFFFFFF : 0xFF6B7394);
        gfx.fill(panelX + 104, listY + 12, panelX + 184, listY + 29, 0xFF3B4CCA);
        gfx.text(this.font, "+ New Empty", panelX + 111, listY + 16, 0xFFFFFFFF);
        gfx.text(this.font, "Name in box above", panelX + 190, listY + 16, 0xFF6B7394);

        List<PlaylistSummary> playlists = YouTubeAudioEngine.getLatestPlaylists();
        int rowY = listY + 32;
        if (playlists.isEmpty()) {
            gfx.text(this.font, "No playlists yet. Click + New Empty or + Save Queue!", panelX + 18, rowY + 6, 0xFF6B7394);
            return;
        }
        for (int i = 0; i < Math.min(4, playlists.size()); i++) {
            PlaylistSummary p = playlists.get(i);
            gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1A1E2E);
            gfx.text(this.font, fitWidth(p.name() + " (" + p.trackCount() + ")", panelW - 134), panelX + 18, rowY + 4, 0xFFE6EAFF);
            gfx.fill(panelX + panelW - 108, rowY + 1, panelX + panelW - 72, rowY + 16, controlsEnabled ? 0xFF3B4CCA : 0xFF2A2F3D);
            gfx.text(this.font, "Play", panelX + panelW - 100, rowY + 4, controlsEnabled ? 0xFFFFFFFF : 0xFF6B7394);
            gfx.fill(panelX + panelW - 68, rowY + 1, panelX + panelW - 38, rowY + 16, controlsEnabled ? 0xFF2B3554 : 0xFF252936);
            gfx.text(this.font, "+Q", panelX + panelW - 59, rowY + 4, controlsEnabled ? 0xFFD5DCFF : 0xFF6B7394);
            gfx.fill(panelX + panelW - 34, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF5A2A35);
            gfx.text(this.font, "X", panelX + panelW - 28, rowY + 4, 0xFFFFD0D5);
            rowY += 19;
        }
    }

    private void renderPlaylistDetailBody(GuiGraphicsExtractor gfx, SyncStatePayload activeSync, SyncStatePayload tabSync, int listY, boolean controlsEnabled) {
        PlaylistDetailPayload detail = YouTubeAudioEngine.getLatestPlaylistDetail();
        List<TrackInfo> tracks = (detail != null && detail.playlistName().equals(editingPlaylistName))
                ? detail.tracks()
                : List.of();

        gfx.fill(panelX + 14, listY - 1, panelX + 56, listY + 12, 0xFF2B3554);
        gfx.text(this.font, "< Back", panelX + 18, listY + 2, 0xFFFFFFFF);
        gfx.text(this.font, fitWidth(editingPlaylistName + " (" + tracks.size() + ")", panelW - 164), panelX + 62, listY + 2, 0xFFE6EAFF);

        boolean hasPlaying = (tabSync != null && tabSync.hasTrack()) || (activeSync != null && activeSync.hasTrack());
        gfx.fill(panelX + panelW - 96, listY - 1, panelX + panelW - 14, listY + 12, hasPlaying ? 0xFF2E6B4F : 0xFF2A2F3D);
        gfx.text(this.font, "+ Add Playing", panelX + panelW - 91, listY + 2, hasPlaying ? 0xFFFFFFFF : 0xFF6B7394);

        String subHint = controlsEnabled ? "Search above to add songs, or click a song to play" : "Search above to add songs to this playlist";
        gfx.text(this.font, subHint, panelX + 14, listY + 15, 0xFF9AA5CE);
        if (tracks.size() > 4) {
            gfx.fill(panelX + panelW - 44, listY + 13, panelX + panelW - 30, listY + 24, 0xFF2B3554);
            gfx.text(this.font, "<", panelX + panelW - 40, listY + 15, 0xFFFFFFFF);
            gfx.fill(panelX + panelW - 28, listY + 13, panelX + panelW - 14, listY + 24, 0xFF2B3554);
            gfx.text(this.font, ">", panelX + panelW - 24, listY + 15, 0xFFFFFFFF);
        }

        int maxStart = Math.max(0, tracks.size() - 4);
        if (playlistScroll > maxStart) playlistScroll = maxStart;
        if (playlistScroll < 0) playlistScroll = 0;

        int rowY = listY + 27;
        if (tracks.isEmpty()) {
            gfx.text(this.font, "Playlist is empty. Search above or click + Add Playing!", panelX + 18, rowY + 6, 0xFF6B7394);
            return;
        }
        for (int i = playlistScroll; i < Math.min(tracks.size(), playlistScroll + 4); i++) {
            TrackInfo t = tracks.get(i);
            gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1A1E2E);
            gfx.text(this.font, fitWidth((i + 1) + ". " + t.title(), panelW - 60), panelX + 18, rowY + 4, 0xFFD5DCFF);
            gfx.fill(panelX + panelW - 34, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF5A2A35);
            gfx.text(this.font, "X", panelX + panelW - 28, rowY + 4, 0xFFFFD0D5);
            rowY += 19;
        }
    }

    private void renderQueueBody(GuiGraphicsExtractor gfx, SyncStatePayload sync, int listY, int npY) {
        int qSize = sync != null ? sync.queue().size() : 0;
        String loopStr = loopTag(sync);
        gfx.text(this.font, selectedMode.name() + " Queue (" + qSize + ")" + loopStr, panelX + 14, listY, 0xFF9AA5CE);
        int rowY = listY + 12;
        if (sync == null || sync.queue().isEmpty()) {
            gfx.text(this.font, "Queue is empty. Search above to Play or +Queue.", panelX + 18, rowY + 6, 0xFF6B7394);
            return;
        }
        int maxRows = Math.min(5, Math.max(0, (npY - rowY - 2) / 19));
        for (int i = 0; i < Math.min(maxRows, sync.queue().size()); i++) {
            TrackInfo t = sync.queue().get(i);
            gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1A1E2E);
            gfx.text(this.font, fitWidth((i + 1) + ". " + t.title(), panelW - 92), panelX + 18, rowY + 4, 0xFFD5DCFF);
            if (i > 0) {
                gfx.fill(panelX + panelW - 64, rowY + 1, panelX + panelW - 38, rowY + 16, 0xFF2B3554);
                gfx.text(this.font, "Top", panelX + panelW - 60, rowY + 4, 0xFFD5DCFF);
            }
            gfx.fill(panelX + panelW - 34, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF5A2A35);
            gfx.text(this.font, "X", panelX + panelW - 28, rowY + 4, 0xFFFFD0D5);
            rowY += 19;
        }
    }

    private void renderJamBody(GuiGraphicsExtractor gfx, JamStatePayload jam, SyncStatePayload jamSync, int listY, int npY) {
        if (jam == null || !jam.inSession()) {
            gfx.fill(panelX + 14, listY, panelX + 146, listY + 18, 0xFF3B4CCA);
            gfx.text(this.font, "+ Create Jam Session", panelX + 22, listY + 5, 0xFFFFFFFF);
            gfx.text(this.font, "Active Sessions:", panelX + 158, listY + 5, 0xFF9AA5CE);

            int rowY = listY + 22;
            if (jam == null || jam.availableSessions().isEmpty()) {
                gfx.text(this.font, "No active Jam Sessions. Create one!", panelX + 18, rowY + 6, 0xFF6B7394);
                return;
            }
            for (int i = 0; i < Math.min(4, jam.availableSessions().size()); i++) {
                JamSessionSummary s = jam.availableSessions().get(i);
                gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 18, 0xFF1A1E2E);
                gfx.text(this.font, fitWidth(s.name() + " (" + s.memberCount() + ")", panelW - 110), panelX + 18, rowY + 5, 0xFFE6EAFF);
                int btnColor = s.requestedByMe() ? 0xFF3A3F54 : 0xFF2E6B4F;
                gfx.fill(panelX + panelW - 88, rowY + 1, panelX + panelW - 16, rowY + 17, btnColor);
                gfx.text(this.font, s.requestedByMe() ? "Requested" : "Join Req", panelX + panelW - 80, rowY + 5, 0xFFFFFFFF);
                rowY += 20;
            }
            return;
        }

        // In Jam Session
        gfx.text(this.font, fitWidth(jam.sessionName() + " (" + jam.members().size() + " members)", panelW - 95), panelX + 14, listY + 3, 0xFF9AE6B4);
        gfx.fill(panelX + panelW - 76, listY, panelX + panelW - 14, listY + 15, 0xFF5A2A35);
        gfx.text(this.font, jam.isHost() ? "Disband" : "Leave", panelX + panelW - 64, listY + 4, 0xFFFFD0D5);

        int nextY = listY + 18;
        if (jam.isHost() && !jam.pendingRequests().isEmpty()) {
            JamMemberInfo req = jam.pendingRequests().get(0);
            gfx.fill(panelX + 14, nextY, panelX + panelW - 14, nextY + 17, 0xFF282E4A);
            gfx.text(this.font, fitWidth("Join req: " + req.name(), panelW - 120), panelX + 18, nextY + 4, 0xFFFFE08A);
            gfx.fill(panelX + panelW - 98, nextY + 1, panelX + panelW - 56, nextY + 16, 0xFF2E6B4F);
            gfx.text(this.font, "Accept", panelX + panelW - 93, nextY + 4, 0xFFFFFFFF);
            gfx.fill(panelX + panelW - 52, nextY + 1, panelX + panelW - 16, nextY + 16, 0xFF5A2A35);
            gfx.text(this.font, "Deny", panelX + panelW - 46, nextY + 4, 0xFFFFD0D5);
            nextY += 20;
        }
        renderQueueBody(gfx, jamSync, nextY, npY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            double mouseX = event.x(), mouseY = event.y();
            int listY = panelY + 68;
            int npY = panelY + panelH - 56;
            List<TrackInfo> results = YouTubeAudioEngine.getLastSearchResults();
            JamStatePayload jam = YouTubeAudioEngine.getLatestJamState();
            boolean controlsEnabled = !(selectedMode == PlayMode.JAM && (jam == null || !jam.inSession()));

            if (viewingPlaylists && editingPlaylistName != null && !results.isEmpty()) {
                if (mouseX >= panelX + panelW - 58 && mouseX <= panelX + panelW - 14 && mouseY >= listY - 1 && mouseY <= listY + 10) {
                    setFocused(null);
                    YouTubeAudioEngine.setSearchResults(List.of());
                    return true;
                }
                int rowY = listY + 12;
                for (int i = 0; i < Math.min(5, results.size()); i++) {
                    TrackInfo t = results.get(i);
                    if (mouseY >= rowY && mouseY <= rowY + 17 && mouseX >= panelX + panelW - 60 && mouseX <= panelX + panelW - 16) {
                        setFocused(null);
                        sendPlaylist(PlaylistAction.ADD_TRACK, editingPlaylistName, -1, t);
                        return true;
                    }
                    rowY += 19;
                }
            } else if (!results.isEmpty() && controlsEnabled) {
                int rowY = listY + 12;
                for (int i = 0; i < Math.min(5, results.size()); i++) {
                    TrackInfo t = results.get(i);
                    if (mouseY >= rowY && mouseY <= rowY + 17) {
                        if (mouseX >= panelX + panelW - 86 && mouseX <= panelX + panelW - 50) {
                            setFocused(null);
                            ClientPlayNetworking.send(new SearchRequestPayload("https://www.youtube.com/watch?v=" + t.videoId(), true, true, selectedMode.ordinal(), BlockPos.ZERO));
                            YouTubeAudioEngine.setSearchResults(List.of());
                            return true;
                        }
                        if (mouseX >= panelX + panelW - 46 && mouseX <= panelX + panelW - 16) {
                            setFocused(null);
                            ClientPlayNetworking.send(new SearchRequestPayload("https://www.youtube.com/watch?v=" + t.videoId(), true, false, selectedMode.ordinal(), BlockPos.ZERO));
                            YouTubeAudioEngine.setSearchResults(List.of());
                            return true;
                        }
                    }
                    rowY += 19;
                }
            } else if (viewingPlaylists) {
                if (editingPlaylistName != null) {
                    if (mouseX >= panelX + 14 && mouseX <= panelX + 56 && mouseY >= listY - 1 && mouseY <= listY + 12) {
                        setFocused(null);
                        editingPlaylistName = null;
                        playlistScroll = 0;
                        return true;
                    }
                    if (mouseX >= panelX + panelW - 96 && mouseX <= panelX + panelW - 14 && mouseY >= listY - 1 && mouseY <= listY + 12) {
                        setFocused(null);
                        SyncStatePayload tabSync = YouTubeAudioEngine.getViewSync(selectedMode);
                        SyncStatePayload activeSync = YouTubeAudioEngine.getMainSync();
                        TrackInfo toAdd = (tabSync != null && tabSync.hasTrack()) ? tabSync.currentTrack()
                                : (activeSync != null && activeSync.hasTrack() ? activeSync.currentTrack() : null);
                        if (toAdd != null) {
                            sendPlaylist(PlaylistAction.ADD_TRACK, editingPlaylistName, -1, toAdd);
                        }
                        return true;
                    }
                    PlaylistDetailPayload detail = YouTubeAudioEngine.getLatestPlaylistDetail();
                    List<TrackInfo> tracks = (detail != null && detail.playlistName().equals(editingPlaylistName))
                            ? detail.tracks()
                            : List.of();
                    if (tracks.size() > 4 && mouseY >= listY + 13 && mouseY <= listY + 24) {
                        if (mouseX >= panelX + panelW - 44 && mouseX <= panelX + panelW - 30) {
                            setFocused(null);
                            playlistScroll = Math.max(0, playlistScroll - 1);
                            return true;
                        }
                        if (mouseX >= panelX + panelW - 28 && mouseX <= panelX + panelW - 14) {
                            setFocused(null);
                            playlistScroll = Math.min(Math.max(0, tracks.size() - 4), playlistScroll + 1);
                            return true;
                        }
                    }
                    int rowY = listY + 27;
                    for (int i = playlistScroll; i < Math.min(tracks.size(), playlistScroll + 4); i++) {
                        if (mouseY >= rowY && mouseY <= rowY + 17 && mouseX >= panelX + 14 && mouseX <= panelX + panelW - 14) {
                            setFocused(null);
                            if (mouseX >= panelX + panelW - 34 && mouseX <= panelX + panelW - 16) {
                                sendPlaylist(PlaylistAction.REMOVE_TRACK, editingPlaylistName, i, EMPTY_TRACK);
                                return true;
                            }
                            if (controlsEnabled) {
                                sendPlaylist(PlaylistAction.PLAY, editingPlaylistName, i, EMPTY_TRACK);
                                viewingPlaylists = false;
                                editingPlaylistName = null;
                            }
                            return true;
                        }
                        rowY += 19;
                    }
                } else {
                    if (mouseY >= listY + 12 && mouseY <= listY + 29) {
                        if (controlsEnabled && mouseX >= panelX + 14 && mouseX <= panelX + 100) {
                            setFocused(null);
                            String name = searchBox.getValue().trim();
                            if (name.isEmpty()) {
                                name = "Playlist " + (YouTubeAudioEngine.getLatestPlaylists().size() + 1);
                            }
                            sendPlaylist(PlaylistAction.SAVE_CURRENT, name, -1, EMPTY_TRACK);
                            searchBox.setValue("");
                            return true;
                        }
                        if (mouseX >= panelX + 104 && mouseX <= panelX + 184) {
                            setFocused(null);
                            String name = searchBox.getValue().trim();
                            if (name.isEmpty()) {
                                name = "Playlist " + (YouTubeAudioEngine.getLatestPlaylists().size() + 1);
                            }
                            YouTubeAudioEngine.setLatestPlaylistDetail(null);
                            sendPlaylist(PlaylistAction.CREATE_EMPTY, name, -1, EMPTY_TRACK);
                            searchBox.setValue("");
                            editingPlaylistName = name;
                            playlistScroll = 0;
                            return true;
                        }
                    }
                    List<PlaylistSummary> playlists = YouTubeAudioEngine.getLatestPlaylists();
                    int rowY = listY + 32;
                    for (int i = 0; i < Math.min(4, playlists.size()); i++) {
                        PlaylistSummary p = playlists.get(i);
                        if (mouseY >= rowY && mouseY <= rowY + 17 && mouseX >= panelX + 14 && mouseX <= panelX + panelW - 14) {
                            setFocused(null);
                            if (controlsEnabled && mouseX >= panelX + panelW - 108 && mouseX <= panelX + panelW - 72) {
                                sendPlaylist(PlaylistAction.PLAY, p.name(), -1, EMPTY_TRACK);
                                viewingPlaylists = false;
                                return true;
                            }
                            if (controlsEnabled && mouseX >= panelX + panelW - 68 && mouseX <= panelX + panelW - 38) {
                                sendPlaylist(PlaylistAction.ENQUEUE, p.name(), -1, EMPTY_TRACK);
                                viewingPlaylists = false;
                                return true;
                            }
                            if (mouseX >= panelX + panelW - 34 && mouseX <= panelX + panelW - 16) {
                                PlaylistDetailPayload cur = YouTubeAudioEngine.getLatestPlaylistDetail();
                                if (cur != null && cur.playlistName().equals(p.name())) {
                                    YouTubeAudioEngine.setLatestPlaylistDetail(null);
                                }
                                sendPlaylist(PlaylistAction.DELETE, p.name(), -1, EMPTY_TRACK);
                                return true;
                            }
                            editingPlaylistName = p.name();
                            playlistScroll = 0;
                            sendPlaylist(PlaylistAction.REQUEST_DETAIL, p.name(), -1, EMPTY_TRACK);
                            return true;
                        }
                        rowY += 19;
                    }
                }
            } else if (selectedMode == PlayMode.JAM) {
                if (jam == null || !jam.inSession()) {
                    if (mouseX >= panelX + 14 && mouseX <= panelX + 146 && mouseY >= listY && mouseY <= listY + 18) {
                        setFocused(null);
                        ClientPlayNetworking.send(new JamActionPayload(JamAction.CREATE.ordinal(), ZERO_UUID, ""));
                        return true;
                    }
                    if (jam != null) {
                        int rowY = listY + 22;
                        for (int i = 0; i < Math.min(4, jam.availableSessions().size()); i++) {
                            JamSessionSummary s = jam.availableSessions().get(i);
                            if (mouseX >= panelX + panelW - 88 && mouseX <= panelX + panelW - 16 && mouseY >= rowY && mouseY <= rowY + 18 && !s.requestedByMe()) {
                                setFocused(null);
                                ClientPlayNetworking.send(new JamActionPayload(JamAction.REQUEST_JOIN.ordinal(), s.sessionId(), ""));
                                return true;
                            }
                            rowY += 20;
                        }
                    }
                } else {
                    if (mouseX >= panelX + panelW - 76 && mouseX <= panelX + panelW - 14 && mouseY >= listY && mouseY <= listY + 15) {
                        setFocused(null);
                        ClientPlayNetworking.send(new JamActionPayload(JamAction.LEAVE.ordinal(), ZERO_UUID, ""));
                        YouTubeAudioEngine.clearJamViewSync();
                        return true;
                    }
                    int nextY = listY + 18;
                    if (jam.isHost() && !jam.pendingRequests().isEmpty()) {
                        JamMemberInfo req = jam.pendingRequests().get(0);
                        if (mouseY >= nextY && mouseY <= nextY + 17) {
                            if (mouseX >= panelX + panelW - 98 && mouseX <= panelX + panelW - 56) {
                                setFocused(null);
                                ClientPlayNetworking.send(new JamActionPayload(JamAction.ACCEPT_REQUEST.ordinal(), req.playerId(), ""));
                                return true;
                            }
                            if (mouseX >= panelX + panelW - 52 && mouseX <= panelX + panelW - 16) {
                                setFocused(null);
                                ClientPlayNetworking.send(new JamActionPayload(JamAction.DENY_REQUEST.ordinal(), req.playerId(), ""));
                                return true;
                            }
                        }
                        nextY += 20;
                    }
                    if (handleQueueClick(YouTubeAudioEngine.getViewSync(PlayMode.JAM), nextY, npY, mouseX, mouseY)) return true;
                }
            } else {
                if (handleQueueClick(YouTubeAudioEngine.getViewSync(selectedMode), listY, npY, mouseX, mouseY)) return true;
            }

            int volX = panelX + 248, volY = panelY + panelH - 26;
            if (mouseX >= volX && mouseX <= volX + 98 && mouseY >= volY && mouseY <= volY + 14) {
                setFocused(null);
                draggingVolume = true;
                YouTubeAudioEngine.setVolume((float) (mouseX - volX) / 96f);
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    private boolean handleQueueClick(SyncStatePayload sync, int listY, int npY, double mouseX, double mouseY) {
        if (sync == null || sync.queue().isEmpty()) return false;
        int rowY = listY + 12;
        int maxRows = Math.min(5, Math.max(0, (npY - rowY - 2) / 19));
        for (int i = 0; i < Math.min(maxRows, sync.queue().size()); i++) {
            if (mouseY >= rowY && mouseY <= rowY + 17 && mouseX >= panelX + 14 && mouseX <= panelX + panelW - 14) {
                setFocused(null);
                if (i > 0 && mouseX >= panelX + panelW - 64 && mouseX <= panelX + panelW - 38) {
                    sendControl(ControlAction.MOVE_TOP, selectedMode, i);
                    return true;
                }
                if (mouseX >= panelX + panelW - 34 && mouseX <= panelX + panelW - 16) {
                    sendControl(ControlAction.REMOVE_AT, selectedMode, i);
                    return true;
                }
                sendControl(ControlAction.PLAY_AT, selectedMode, i);
                return true;
            }
            rowY += 19;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingVolume && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            int volX = panelX + 248;
            YouTubeAudioEngine.setVolume((float) (event.x() - volX) / 96f);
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
