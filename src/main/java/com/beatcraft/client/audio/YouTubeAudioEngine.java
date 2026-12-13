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
import org.lwjgl.openal.AL10;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

public final class YouTubeAudioEngine {
    private static final AudioDataFormat PCM_FORMAT = new Pcm16AudioDataFormat(2, 48000, 960, false);

    private static AudioPlayerManager manager;
    private static AudioPlayer player;
    private static Thread streamThread;
    private static volatile boolean running = true;

    private static int alSource = 0;
    private static final int[] AL_BUFFERS = new int[8];
    private static boolean alReady = false;

    private static volatile float masterVolume = 0.7f;
    private static volatile String activeVideoId = "";
    private static volatile SyncStatePayload latestSync = null;
    private static volatile List<TrackInfo> lastSearchResults = List.of();

    private YouTubeAudioEngine() {}

    public static void init() {
        manager = new DefaultAudioPlayerManager();
        manager.getConfiguration().setOutputFormat(PCM_FORMAT);
        manager.registerSourceManager(new YoutubeAudioSourceManager());
        player = manager.createPlayer();

        streamThread = new Thread(YouTubeAudioEngine::audioLoop, "BeatCraft-OpenAL");
        streamThread.setDaemon(true);
        streamThread.start();
    }

    public static float getVolume() { return masterVolume; }
    public static void setVolume(float v) {
        masterVolume = Math.clamp(v, 0f, 1f);
        if (alReady) AL10.alSourcef(alSource, AL10.AL_GAIN, masterVolume);
    }

    public static SyncStatePayload getLatestSync() { return latestSync; }
    public static List<TrackInfo> getLastSearchResults() { return lastSearchResults; }
    public static void setSearchResults(List<TrackInfo> list) { lastSearchResults = list; }

    public static void applySync(SyncStatePayload sync) {
        latestSync = sync;
        if (!sync.hasTrack() || sync.currentTrack().videoId().isEmpty()) {
            activeVideoId = "";
            player.stopTrack();
            return;
        }
        player.setPaused(sync.paused());

        if (!sync.currentTrack().videoId().equals(activeVideoId)) {
            activeVideoId = sync.currentTrack().videoId();
            String url = "https://www.youtube.com/watch?v=" + activeVideoId;
            manager.loadItem(url, new AudioLoadResultHandler() {
                @Override
                public void trackLoaded(AudioTrack track) {
                    long targetPos = sync.positionMs();
                    if (targetPos > 1500 && track.isSeekable()) {
                        track.setPosition(targetPos);
                    }
                    player.playTrack(track);
                }
                @Override public void playlistLoaded(AudioPlaylist playlist) {}
                @Override public void noMatches() {}
                @Override public void loadFailed(FriendlyException exception) {}
            });
        }
    }

    public static void updateSpatialPosition() {
        if (!alReady || latestSync == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        if (latestSync.modeOrdinal() == PlayMode.SPEAKER.ordinal()) {
            BlockPos pos = latestSync.speakerPos();
            AL10.alSourcei(alSource, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
            AL10.alSource3f(alSource, AL10.AL_POSITION, pos.getX() + 0.5f, pos.getY() + 0.5f, pos.getZ() + 0.5f);
            AL10.alSourcef(alSource, AL10.AL_REFERENCE_DISTANCE, 4.0f);
            AL10.alSourcef(alSource, AL10.AL_MAX_DISTANCE, 28.0f);
            AL10.alSourcef(alSource, AL10.AL_ROLLOFF_FACTOR, 1.0f);
        } else {
            AL10.alSourcei(alSource, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
            AL10.alSource3f(alSource, AL10.AL_POSITION, 0f, 0f, 0f);
        }
    }

    private static void ensureOpenAl() {
        if (alReady) return;
        alSource = AL10.alGenSources();
        for (int i = 0; i < AL_BUFFERS.length; i++) {
            AL_BUFFERS[i] = AL10.alGenBuffers();
        }
        AL10.alSourcef(alSource, AL10.AL_GAIN, masterVolume);
        alReady = true;
    }

    private static void audioLoop() {
        int nextBuf = 0;
        int queuedInit = 0;
        while (running) {
            try {
                Thread.sleep(15);
                if (player == null || player.getPlayingTrack() == null || player.isPaused()) continue;
                ensureOpenAl();

                int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
                while (processed > 0) {
                    int unqueued = AL10.alSourceUnqueueBuffers(alSource);
                    AudioFrame frame = player.provide();
                    if (frame != null) {
                        queuePcm(unqueued, frame.getData());
                    } else {
                        break;
                    }
                    processed--;
                }

                if (queuedInit < AL_BUFFERS.length) {
                    AudioFrame frame = player.provide();
                    if (frame != null) {
                        queuePcm(AL_BUFFERS[nextBuf++ % AL_BUFFERS.length], frame.getData());
                        queuedInit++;
                    }
                }

                if (AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING
                        && AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED) > 0) {
                    AL10.alSourcePlay(alSource);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void queuePcm(int bufferId, byte[] pcmBytes) {
        ByteBuffer direct = ByteBuffer.allocateDirect(pcmBytes.length).order(ByteOrder.nativeOrder());
        direct.put(pcmBytes).flip();
        AL10.alBufferData(bufferId, AL10.AL_FORMAT_STEREO16, direct, 48000);
        AL10.alSourceQueueBuffers(alSource, bufferId);
    }
}
