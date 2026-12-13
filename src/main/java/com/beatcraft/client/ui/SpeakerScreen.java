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

public class SpeakerScreen extends Screen {
    private static final TrackInfo EMPTY_TRACK = new TrackInfo("", "", "", 0L);

    private final BlockPos speakerPos;
    private boolean initialized = false;
    private EditBox searchBox;
    private Button playlistsButton;
    private Button loopButton;
    private boolean viewingPlaylists = false;
    private String editingPlaylistName = null;
    private int playlistScroll = 0;
    private boolean draggingVolume = false;
    private long lastFrameMs = Util.getMillis();

    private int panelX, panelY;
    private final int panelW = 350, panelH = 236;

    public SpeakerScreen(BlockPos speakerPos) {
        super(Component.literal("Jukebox Speaker"));
        this.speakerPos = speakerPos;
    }

    @Override
    protected void init() {
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        String prevQuery = (searchBox != null) ? searchBox.getValue() : "";
        if (!initialized) {
            YouTubeAudioEngine.setSearchResults(List.of());
        }

        playlistsButton = addRenderableWidget(Button.builder(Component.literal("Playlists"), b -> {
            viewingPlaylists = !viewingPlaylists;
            if (!viewingPlaylists) editingPlaylistName = null;
            YouTubeAudioEngine.setSearchResults(List.of());
            if (viewingPlaylists) {
                sendPlaylist(PlaylistAction.REQUEST_LIST, "", -1, EMPTY_TRACK);
            }
        }).bounds(panelX + panelW - 76, panelY + 10, 62, 16).build());

        searchBox = new EditBox(this.font, panelX + 14, panelY + 36, panelW - 92, 18, Component.literal("Search YouTube or paste URL..."));
        searchBox.setMaxLength(256);
        searchBox.setHint(Component.literal("Search YouTube or paste URL..."));
        searchBox.setValue(prevQuery);
        addRenderableWidget(searchBox);

        addRenderableWidget(Button.builder(Component.literal("Search"), b -> {
            String q = searchBox.getValue().trim();
            if (!q.isEmpty()) {
                if (editingPlaylistName == null) {
                    viewingPlaylists = false;
                }
                ClientPlayNetworking.send(new SearchRequestPayload(q, false, false, PlayMode.SPEAKER.ordinal(), speakerPos));
            }
        }).bounds(panelX + panelW - 72, panelY + 35, 58, 20).build());

        int ctrlY = panelY + panelH - 30;
        addRenderableWidget(Button.builder(Component.literal("Play/Pause"), b -> sendControl(ControlAction.PLAY_PAUSE, -1))
                .bounds(panelX + 14, ctrlY, 52, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Skip"), b -> sendControl(ControlAction.SKIP, -1))
                .bounds(panelX + 68, ctrlY, 26, 20).build());
        loopButton = addRenderableWidget(Button.builder(Component.literal("Loop:Off"), b -> sendControl(ControlAction.LOOP, -1))
                .bounds(panelX + 96, ctrlY, 48, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Shuf"), b -> sendControl(ControlAction.SHUFFLE, -1))
                .bounds(panelX + 146, ctrlY, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Stop"), b -> sendControl(ControlAction.CLEAR, -1))
                .bounds(panelX + 176, ctrlY, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal(YouTubeAudioEngine.isMuted(PlayMode.SPEAKER, speakerPos) ? "Unm" : "Mute"), b -> {
            YouTubeAudioEngine.toggleMute(PlayMode.SPEAKER, speakerPos);
            b.setMessage(Component.literal(YouTubeAudioEngine.isMuted(PlayMode.SPEAKER, speakerPos) ? "Unm" : "Mute"));
        }).bounds(panelX + 206, ctrlY, 30, 20).build());

        if (!initialized) {
            initialized = true;
            sendControl(ControlAction.REQUEST_SYNC, -1);
            sendPlaylist(PlaylistAction.REQUEST_LIST, "", -1, EMPTY_TRACK);
        }
    }

    private void sendControl(ControlAction action, int idx) {
        ClientPlayNetworking.send(new ControlActionPayload(action.ordinal(), PlayMode.SPEAKER.ordinal(), idx, speakerPos));
    }

    private void sendPlaylist(PlaylistAction action, String name, int idx, TrackInfo track) {
        ClientPlayNetworking.send(new PlaylistActionPayload(action.ordinal(), PlayMode.SPEAKER.ordinal(), speakerPos, name, idx, track));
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
        if (playlistsButton != null) {
            playlistsButton.setMessage(Component.literal(viewingPlaylists ? "Queue" : "Playlists"));
        }
        SyncStatePayload sync = YouTubeAudioEngine.getSpeakerViewSync(speakerPos);
        if (loopButton != null) {
            loopButton.setMessage(Component.literal(loopButtonLabel(sync)));
        }
        long nowMs = Util.getMillis();
        lastFrameMs = nowMs;
        float eqPhase = (nowMs % 6283L) * 0.006f;

        gfx.fill(panelX - 1, panelY - 1, panelX + panelW + 1, panelY + panelH + 1, 0xFF6B533E);
        gfx.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xEA16131D);

        gfx.text(this.font, "Jukebox Speaker (" + speakerPos.getX() + ", " + speakerPos.getY() + ", " + speakerPos.getZ() + ")",
                panelX + 14, panelY + 14, 0xFFFFD18A);

        List<TrackInfo> results = YouTubeAudioEngine.getLastSearchResults();

        int listY = panelY + 62;
        boolean showPlaylistAddResults = viewingPlaylists && editingPlaylistName != null && !results.isEmpty();
        if (showPlaylistAddResults) {
            gfx.text(this.font, fitWidth("Add to: " + editingPlaylistName, panelW - 84), panelX + 14, listY, 0xFF9AE6B4);
            gfx.fill(panelX + panelW - 58, listY - 1, panelX + panelW - 14, listY + 10, 0xFF2B3554);
            gfx.text(this.font, "Done", panelX + panelW - 47, listY + 1, 0xFFFFFFFF);
            int rowY = listY + 12;
            for (int i = 0; i < Math.min(5, results.size()); i++) {
                TrackInfo t = results.get(i);
                gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1E1B2B);
                gfx.text(this.font, fitWidth(t.title(), panelW - 88), panelX + 18, rowY + 4, 0xFFE6EAFF);
                gfx.fill(panelX + panelW - 60, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF2E6B4F);
                gfx.text(this.font, "+ Add", panelX + panelW - 51, rowY + 4, 0xFFFFFFFF);
                rowY += 19;
            }
        } else if (!results.isEmpty()) {
            gfx.text(this.font, "Search Results  (Play = Now, +Q = Add to Queue)", panelX + 14, listY, 0xFF9AA5CE);
            int rowY = listY + 12;
            for (int i = 0; i < Math.min(5, results.size()); i++) {
                TrackInfo t = results.get(i);
                gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1E1B2B);
                gfx.text(this.font, fitWidth(t.title(), panelW - 110), panelX + 18, rowY + 4, 0xFFE6EAFF);
                gfx.fill(panelX + panelW - 86, rowY + 1, panelX + panelW - 50, rowY + 16, 0xFFB86B2B);
                gfx.text(this.font, "Play", panelX + panelW - 78, rowY + 4, 0xFFFFFFFF);
                gfx.fill(panelX + panelW - 46, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF2B3554);
                gfx.text(this.font, "+Q", panelX + panelW - 37, rowY + 4, 0xFFD5DCFF);
                rowY += 19;
            }
        } else if (viewingPlaylists) {
            if (editingPlaylistName != null) {
                PlaylistDetailPayload detail = YouTubeAudioEngine.getLatestPlaylistDetail();
                List<TrackInfo> tracks = (detail != null && detail.playlistName().equals(editingPlaylistName))
                        ? detail.tracks()
                        : List.of();

                gfx.fill(panelX + 14, listY - 1, panelX + 56, listY + 12, 0xFF2B3554);
                gfx.text(this.font, "< Back", panelX + 18, listY + 2, 0xFFFFFFFF);
                gfx.text(this.font, fitWidth(editingPlaylistName + " (" + tracks.size() + ")", panelW - 164), panelX + 62, listY + 2, 0xFFE6EAFF);

                boolean hasPlaying = sync != null && sync.hasTrack();
                gfx.fill(panelX + panelW - 96, listY - 1, panelX + panelW - 14, listY + 12, hasPlaying ? 0xFF2E6B4F : 0xFF2A2F3D);
                gfx.text(this.font, "+ Add Playing", panelX + panelW - 91, listY + 2, hasPlaying ? 0xFFFFFFFF : 0xFF7D748E);

                gfx.text(this.font, "Search above to add songs, or click a song to play", panelX + 14, listY + 15, 0xFF9AA5CE);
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
                    gfx.text(this.font, "Playlist is empty. Search above or click + Add Playing!", panelX + 18, rowY + 6, 0xFF7D748E);
                } else {
                    for (int i = playlistScroll; i < Math.min(tracks.size(), playlistScroll + 4); i++) {
                        TrackInfo t = tracks.get(i);
                        gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1E1B2B);
                        gfx.text(this.font, fitWidth((i + 1) + ". " + t.title(), panelW - 60), panelX + 18, rowY + 4, 0xFFD5DCFF);
                        gfx.fill(panelX + panelW - 34, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF5A2A35);
                        gfx.text(this.font, "X", panelX + panelW - 28, rowY + 4, 0xFFFFD0D5);
                        rowY += 19;
                    }
                }
            } else {
                gfx.text(this.font, "Playlists (Target: Speaker - click row to edit)", panelX + 14, listY, 0xFF9AA5CE);
                gfx.fill(panelX + 14, listY + 12, panelX + 100, listY + 29, 0xFF2E6B4F);
                gfx.text(this.font, "+ Save Queue", panelX + 21, listY + 16, 0xFFFFFFFF);
                gfx.fill(panelX + 104, listY + 12, panelX + 184, listY + 29, 0xFFB86B2B);
                gfx.text(this.font, "+ New Empty", panelX + 111, listY + 16, 0xFFFFFFFF);
                gfx.text(this.font, "Name in box above", panelX + 190, listY + 16, 0xFF7D748E);

                List<PlaylistSummary> playlists = YouTubeAudioEngine.getLatestPlaylists();
                int rowY = listY + 32;
                if (playlists.isEmpty()) {
                    gfx.text(this.font, "No playlists yet. Click + New Empty or + Save Queue!", panelX + 18, rowY + 6, 0xFF7D748E);
                } else {
                    for (int i = 0; i < Math.min(4, playlists.size()); i++) {
                        PlaylistSummary p = playlists.get(i);
                        gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1E1B2B);
                        gfx.text(this.font, fitWidth(p.name() + " (" + p.trackCount() + ")", panelW - 134), panelX + 18, rowY + 4, 0xFFE6EAFF);
                        gfx.fill(panelX + panelW - 108, rowY + 1, panelX + panelW - 72, rowY + 16, 0xFFB86B2B);
                        gfx.text(this.font, "Play", panelX + panelW - 100, rowY + 4, 0xFFFFFFFF);
                        gfx.fill(panelX + panelW - 68, rowY + 1, panelX + panelW - 38, rowY + 16, 0xFF2B3554);
                        gfx.text(this.font, "+Q", panelX + panelW - 59, rowY + 4, 0xFFD5DCFF);
                        gfx.fill(panelX + panelW - 34, rowY + 1, panelX + panelW - 16, rowY + 16, 0xFF5A2A35);
                        gfx.text(this.font, "X", panelX + panelW - 28, rowY + 4, 0xFFFFD0D5);
                        rowY += 19;
                    }
                }
            }
        } else {
            int qSize = sync != null ? sync.queue().size() : 0;
            String loopStr = loopTag(sync);
            gfx.text(this.font, "Speaker Queue (" + qSize + ")" + loopStr, panelX + 14, listY, 0xFF9AA5CE);
            int rowY = listY + 12;
            if (sync == null || sync.queue().isEmpty()) {
                gfx.text(this.font, "Speaker queue is empty. Search above to play 3D audio.", panelX + 18, rowY + 6, 0xFF7D748E);
            } else {
                for (int i = 0; i < Math.min(5, sync.queue().size()); i++) {
                    TrackInfo t = sync.queue().get(i);
                    gfx.fill(panelX + 14, rowY, panelX + panelW - 14, rowY + 17, 0xFF1E1B2B);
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
        }

        int npY = panelY + panelH - 56;
        gfx.fill(panelX + 14, npY, panelX + panelW - 14, npY + 20, 0xFF211C2E);
        boolean speakerMuted = sync != null && sync.hasTrack() && YouTubeAudioEngine.isMuted(PlayMode.SPEAKER, speakerPos);
        String status = YouTubeAudioEngine.getSpeakerStatusText(speakerPos);
        String muteTag = speakerMuted ? "[MUTED] " : "";
        String nowTitle = (sync != null && sync.hasTrack())
                ? fitWidth(muteTag + (status.isEmpty() ? "" : "[" + status + "] ") + sync.currentTrack().title(), panelW - 88)
                : "Speaker idle";
        gfx.text(this.font, nowTitle, panelX + 38, npY + 6, 0xFFFFFFFF);

        boolean playing = sync != null && sync.hasTrack() && !sync.paused() && !speakerMuted;
        for (int b = 0; b < 5; b++) {
            int bh = playing ? 3 + (int) ((Math.sin(eqPhase + b * 1.1) + 1.0) * 5.0) : 2;
            int bx = panelX + 18 + b * 3;
            gfx.fill(bx, npY + 15 - bh, bx + 2, npY + 15, 0xFFFFA94D);
        }

        int volX = panelX + 240;
        int volY = panelY + panelH - 22;
        int volW = 96;
        gfx.fill(volX, volY, volX + volW, volY + 4, 0xFF2B324A);
        int fillW = (int) (volW * YouTubeAudioEngine.getVolume());
        gfx.fill(volX, volY, volX + fillW, volY + 4, 0xFFFFA94D);
        gfx.text(this.font, "Vol " + (int) (YouTubeAudioEngine.getVolume() * 100) + "%", volX, volY - 11, 0xFF9AA5CE);

        super.extractRenderState(gfx, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            double mouseX = event.x(), mouseY = event.y();
            int listY = panelY + 62;
            List<TrackInfo> results = YouTubeAudioEngine.getLastSearchResults();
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
            } else if (!results.isEmpty()) {
                int rowY = listY + 12;
                for (int i = 0; i < Math.min(5, results.size()); i++) {
                    TrackInfo t = results.get(i);
                    if (mouseY >= rowY && mouseY <= rowY + 17) {
                        if (mouseX >= panelX + panelW - 86 && mouseX <= panelX + panelW - 50) {
                            setFocused(null);
                            ClientPlayNetworking.send(new SearchRequestPayload("https://www.youtube.com/watch?v=" + t.videoId(), true, true, PlayMode.SPEAKER.ordinal(), speakerPos));
                            YouTubeAudioEngine.setSearchResults(List.of());
                            return true;
                        }
                        if (mouseX >= panelX + panelW - 46 && mouseX <= panelX + panelW - 16) {
                            setFocused(null);
                            ClientPlayNetworking.send(new SearchRequestPayload("https://www.youtube.com/watch?v=" + t.videoId(), true, false, PlayMode.SPEAKER.ordinal(), speakerPos));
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
                        SyncStatePayload sync = YouTubeAudioEngine.getSpeakerViewSync(speakerPos);
                        if (sync != null && sync.hasTrack()) {
                            sendPlaylist(PlaylistAction.ADD_TRACK, editingPlaylistName, -1, sync.currentTrack());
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
                            sendPlaylist(PlaylistAction.PLAY, editingPlaylistName, i, EMPTY_TRACK);
                            viewingPlaylists = false;
                            editingPlaylistName = null;
                            return true;
                        }
                        rowY += 19;
                    }
                } else {
                    if (mouseY >= listY + 12 && mouseY <= listY + 29) {
                        if (mouseX >= panelX + 14 && mouseX <= panelX + 100) {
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
                            if (mouseX >= panelX + panelW - 108 && mouseX <= panelX + panelW - 72) {
                                sendPlaylist(PlaylistAction.PLAY, p.name(), -1, EMPTY_TRACK);
                                viewingPlaylists = false;
                                return true;
                            }
                            if (mouseX >= panelX + panelW - 68 && mouseX <= panelX + panelW - 38) {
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
            } else {
                SyncStatePayload sync = YouTubeAudioEngine.getSpeakerViewSync(speakerPos);
                if (sync != null && !sync.queue().isEmpty()) {
                    int rowY = listY + 12;
                    for (int i = 0; i < Math.min(5, sync.queue().size()); i++) {
                        if (mouseY >= rowY && mouseY <= rowY + 17 && mouseX >= panelX + 14 && mouseX <= panelX + panelW - 14) {
                            setFocused(null);
                            if (i > 0 && mouseX >= panelX + panelW - 64 && mouseX <= panelX + panelW - 38) {
                                sendControl(ControlAction.MOVE_TOP, i);
                                return true;
                            }
                            if (mouseX >= panelX + panelW - 34 && mouseX <= panelX + panelW - 16) {
                                sendControl(ControlAction.REMOVE_AT, i);
                                return true;
                            }
                            sendControl(ControlAction.PLAY_AT, i);
                            return true;
                        }
                        rowY += 19;
                    }
                }
            }

            int volX = panelX + 240, volY = panelY + panelH - 26;
            if (mouseX >= volX && mouseX <= volX + 98 && mouseY >= volY && mouseY <= volY + 14) {
                setFocused(null);
                draggingVolume = true;
                YouTubeAudioEngine.setVolume((float) (mouseX - volX) / 96f);
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingVolume && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            int volX = panelX + 240;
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
