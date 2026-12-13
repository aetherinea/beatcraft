package com.beatcraft.client.audio;

import com.beatcraft.network.BeatCraftPayloads.PlayMode;
import com.beatcraft.network.BeatCraftPayloads.SyncStatePayload;
import com.beatcraft.network.BeatCraftPayloads.TrackInfo;
import com.sedmelluq.discord.lavaplayer.format.AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.format.Pcm16AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.*;
import java.util.List;

public final class YouTubeAudioEngine {
    private static final Logger LOGGER = LoggerFactory.getLogger("BeatCraft-Audio");
    private static final AudioDataFormat PCM_FORMAT = new Pcm16AudioDataFormat(2, 48000, 960, false);
    private static final AudioFormat JAVA_AUDIO_FORMAT = new AudioFormat(48000f, 16, 2, true, false);

    private static AudioPlayerManager manager;
    private static AudioPlayer player;
    private static Thread audioThread;
    private static volatile boolean running = true;

    private static SourceDataLine line;
    private static volatile float masterVolume = 0.7f;
    private static volatile String activeVideoId = "";
    private static volatile String statusText = "";
    private static volatile SyncStatePayload latestSync = null;
    private static volatile List<TrackInfo> lastSearchResults = List.of();
    private static volatile float spatialGain = 1.0f;

    private YouTubeAudioEngine() {}

    public static void init() {
        running = true;
        manager = new DefaultAudioPlayerManager();
        manager.getConfiguration().setOutputFormat(PCM_FORMAT);
        manager.registerSourceManager(new YoutubeAudioSourceManager());
        player = manager.createPlayer();

        audioThread = new Thread(YouTubeAudioEngine::audioLoop, "BeatCraft-Audio");
        audioThread.setDaemon(true);
        audioThread.start();
    }

    public static void stopPlayback() {
        activeVideoId = "";
        statusText = "";
        latestSync = null;
        if (player != null) player.stopTrack();
        if (line != null) line.flush();
    }

    public static void shutdown() {
        running = false;
        if (audioThread != null) audioThread.interrupt();
        stopPlayback();
        if (line != null) {
            line.close();
            line = null;
        }
        if (manager != null) manager.shutdown();
    }

    public static float getVolume() { return masterVolume; }

    public static void setVolume(float v) {
        masterVolume = Math.clamp(v, 0f, 1f);
    }

    public static String getStatusText() { return statusText; }
    public static SyncStatePayload getLatestSync() { return latestSync; }
    public static List<TrackInfo> getLastSearchResults() { return lastSearchResults; }
    public static void setSearchResults(List<TrackInfo> list) { lastSearchResults = list; }

    public static void applySync(SyncStatePayload sync) {
        latestSync = sync;
        if (!sync.hasTrack() || sync.currentTrack().videoId().isEmpty()) {
            stopPlayback();
            return;
        }

        player.setPaused(sync.paused());
        if (sync.paused() && line != null) {
            line.flush();
        }

        long elapsed = Math.max(0L, System.currentTimeMillis() - sync.serverEpochMs());
        long targetPos = sync.paused() ? sync.positionMs() : sync.positionMs() + elapsed;

        if (!sync.currentTrack().videoId().equals(activeVideoId)) {
            activeVideoId = sync.currentTrack().videoId();
            statusText = "Buffering...";
            if (line != null) line.flush();

            final String requestedId = activeVideoId;
            String url = "https://www.youtube.com/watch?v=" + requestedId;
            manager.loadItem(url, new AudioLoadResultHandler() {
                @Override
                public void trackLoaded(AudioTrack track) {
                    if (!requestedId.equals(activeVideoId)) return;
                    if (targetPos > 1200 && track.isSeekable()) {
                        track.setPosition(targetPos);
                    }
                    statusText = "";
                    player.playTrack(track);
                    LOGGER.info("Now playing on client: {}", track.getInfo().title);
                }
                @Override public void playlistLoaded(AudioPlaylist playlist) {}
                @Override public void noMatches() {
                    LOGGER.warn("No matches for videoId {}", requestedId);
                    if (requestedId.equals(activeVideoId)) {
                        statusText = "Stream unavailable";
                        activeVideoId = "";
                    }
                }
                @Override public void loadFailed(FriendlyException exception) {
                    LOGGER.error("Failed to load YouTube audio on client for {}", requestedId, exception);
                    if (requestedId.equals(activeVideoId)) {
                        statusText = "Load failed (check log)";
                        activeVideoId = "";
                    }
                }
            });
        } else {
            AudioTrack current = player.getPlayingTrack();
            if (current != null && current.isSeekable() && Math.abs(current.getPosition() - targetPos) > 1500L) {
                current.setPosition(targetPos);
                if (line != null) line.flush();
            }
        }
    }

    public static void tickClient() {
        SyncStatePayload sync = latestSync;
        if (sync == null || !sync.hasTrack() || sync.paused()) {
            spatialGain = 1.0f;
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        // Mute/stop vanilla Minecraft background music while BeatCraft is actively playing
        mc.getMusicManager().stopPlaying();
        mc.getSoundManager().stop(null, SoundSource.MUSIC);

        if (sync.modeOrdinal() == PlayMode.SPEAKER.ordinal() && mc.player != null) {
            BlockPos pos = sync.speakerPos();
            double dist = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
            spatialGain = (float) Math.clamp(1.0 - (dist / 28.0), 0.0, 1.0);
        } else {
            spatialGain = 1.0f;
        }
    }

    private static void ensureLine() throws LineUnavailableException {
        if (line != null && line.isOpen()) return;
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, JAVA_AUDIO_FORMAT);
        line = (SourceDataLine) AudioSystem.getLine(info);
        line.open(JAVA_AUDIO_FORMAT, 16384);
        line.start();
    }

    private static void audioLoop() {
        while (running) {
            try {
                if (player == null || player.getPlayingTrack() == null || player.isPaused()) {
                    Thread.sleep(25);
                    continue;
                }
                AudioFrame frame = player.provide();
                if (frame == null) {
                    Thread.sleep(10);
                    continue;
                }
                ensureLine();
                byte[] data = frame.getData();
                float gain = masterVolume * spatialGain;
                if (gain < 0.999f) {
                    byte[] scaled = new byte[data.length];
                    for (int i = 0; i + 1 < data.length; i += 2) {
                        short sample = (short) ((data[i] & 0xFF) | (data[i + 1] << 8));
                        int adj = Math.clamp((int) (sample * gain), Short.MIN_VALUE, Short.MAX_VALUE);
                        scaled[i] = (byte) (adj & 0xFF);
                        scaled[i + 1] = (byte) ((adj >> 8) & 0xFF);
                    }
                    line.write(scaled, 0, scaled.length);
                } else {
                    line.write(data, 0, data.length);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Throwable t) {
                LOGGER.error("Audio output error", t);
                try { Thread.sleep(200); } catch (InterruptedException ignored) { break; }
            }
        }
    }
}
