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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

public final class YouTubeAudioEngine {
    private static final AudioDataFormat PCM_FORMAT = new Pcm16AudioDataFormat(2, 48000, 960, false);
    private static final int NUM_BUFFERS = 10;

    private static AudioPlayerManager manager;
    private static AudioPlayer player;
    private static Thread decodeThread;
    private static volatile boolean running = true;

    private static final ConcurrentLinkedQueue<byte[]> PCM_QUEUE = new ConcurrentLinkedQueue<>();
    private static final Deque<Integer> FREE_BUFFERS = new ArrayDeque<>();
    private static int alSource = 0;
    private static int[] alBuffers = null;
    private static boolean alReady = false;
    private static ByteBuffer scratchBuffer = ByteBuffer.allocateDirect(8192).order(ByteOrder.nativeOrder());

    private static volatile float masterVolume = 0.7f;
    private static volatile String activeVideoId = "";
    private static volatile SyncStatePayload latestSync = null;
    private static volatile List<TrackInfo> lastSearchResults = List.of();
    private static int lastSpatialMode = -1;
    private static BlockPos lastSpeakerPos = BlockPos.ZERO;

    private YouTubeAudioEngine() {}

    public static void init() {
        running = true;
        manager = new DefaultAudioPlayerManager();
        manager.getConfiguration().setOutputFormat(PCM_FORMAT);
        manager.registerSourceManager(new YoutubeAudioSourceManager());
        player = manager.createPlayer();

        decodeThread = new Thread(YouTubeAudioEngine::decodeLoop, "BeatCraft-Decoder");
        decodeThread.setDaemon(true);
        decodeThread.start();
    }

    public static void stopPlayback() {
        activeVideoId = "";
        latestSync = null;
        if (player != null) player.stopTrack();
        PCM_QUEUE.clear();
        flushOpenAl();
    }

    public static void shutdown() {
        running = false;
        if (decodeThread != null) decodeThread.interrupt();
        stopPlayback();
        if (alReady) {
            AL10.alDeleteSources(alSource);
            if (alBuffers != null) AL10.alDeleteBuffers(alBuffers);
            alReady = false;
        }
        if (manager != null) manager.shutdown();
    }

    public static float getVolume() { return masterVolume; }

    public static void setVolume(float v) {
        masterVolume = Math.clamp(v, 0f, 1f);
        if (alReady && AL10.alIsSource(alSource)) {
            AL10.alSourcef(alSource, AL10.AL_GAIN, masterVolume);
        }
    }

    public static SyncStatePayload getLatestSync() { return latestSync; }
    public static List<TrackInfo> getLastSearchResults() { return lastSearchResults; }
    public static void setSearchResults(List<TrackInfo> list) { lastSearchResults = list; }

    public static void applySync(SyncStatePayload sync) {
        latestSync = sync;
        if (!sync.hasTrack() || sync.currentTrack().videoId().isEmpty()) {
            stopPlayback();
            return;
        }

        boolean wasPaused = player.isPaused();
        player.setPaused(sync.paused());
        if (sync.paused() && !wasPaused && alReady && AL10.alIsSource(alSource)) {
            AL10.alSourcePause(alSource);
        }

        long elapsed = Math.max(0L, System.currentTimeMillis() - sync.serverEpochMs());
        long targetPos = sync.paused() ? sync.positionMs() : sync.positionMs() + elapsed;

        if (!sync.currentTrack().videoId().equals(activeVideoId)) {
            activeVideoId = sync.currentTrack().videoId();
            PCM_QUEUE.clear();
            flushOpenAl();

            final String requestedId = activeVideoId;
            String url = "https://www.youtube.com/watch?v=" + requestedId;
            manager.loadItem(url, new AudioLoadResultHandler() {
                @Override
                public void trackLoaded(AudioTrack track) {
                    if (!requestedId.equals(activeVideoId)) return;
                    if (targetPos > 1200 && track.isSeekable()) {
                        track.setPosition(targetPos);
                    }
                    player.playTrack(track);
                }
                @Override public void playlistLoaded(AudioPlaylist playlist) {}
                @Override public void noMatches() {
                    if (requestedId.equals(activeVideoId)) activeVideoId = "";
                }
                @Override public void loadFailed(FriendlyException exception) {
                    if (requestedId.equals(activeVideoId)) activeVideoId = "";
                }
            });
        } else {
            AudioTrack current = player.getPlayingTrack();
            if (current != null && current.isSeekable() && Math.abs(current.getPosition() - targetPos) > 1500L) {
                current.setPosition(targetPos);
                PCM_QUEUE.clear();
                flushOpenAl();
            }
        }
    }

    public static void tickClient() {
        if (latestSync == null || !latestSync.hasTrack() || latestSync.paused()) return;
        if (!ensureOpenAl()) return;

        updateSpatialIfNeeded();

        int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
        while (processed > 0) {
            int bufId = AL10.alSourceUnqueueBuffers(alSource);
            FREE_BUFFERS.addLast(bufId);
            processed--;
        }

        while (!FREE_BUFFERS.isEmpty()) {
            byte[] pcm = PCM_QUEUE.poll();
            if (pcm == null) break;
            int bufId = FREE_BUFFERS.removeFirst();
            queuePcm(bufId, pcm);
        }

        if (AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING
                && AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED) > 0) {
            AL10.alSourcePlay(alSource);
        }
    }

    private static void updateSpatialIfNeeded() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || latestSync == null) return;
        int mode = latestSync.modeOrdinal();
        BlockPos pos = latestSync.speakerPos();
        if (mode == lastSpatialMode && pos.equals(lastSpeakerPos)) return;

        lastSpatialMode = mode;
        lastSpeakerPos = pos;

        if (mode == PlayMode.SPEAKER.ordinal()) {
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

    private static boolean ensureOpenAl() {
        if (alReady && AL10.alIsSource(alSource)) return true;
        try {
            alSource = AL10.alGenSources();
            alBuffers = new int[NUM_BUFFERS];
            FREE_BUFFERS.clear();
            for (int i = 0; i < NUM_BUFFERS; i++) {
                alBuffers[i] = AL10.alGenBuffers();
                FREE_BUFFERS.addLast(alBuffers[i]);
            }
            AL10.alSourcef(alSource, AL10.AL_GAIN, masterVolume);
            lastSpatialMode = -1;
            alReady = true;
            return true;
        } catch (Throwable t) {
            alReady = false;
            return false;
        }
    }

    private static void flushOpenAl() {
        if (!alReady || !AL10.alIsSource(alSource)) return;
        AL10.alSourceStop(alSource);
        int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
        while (queued > 0) {
            FREE_BUFFERS.addLast(AL10.alSourceUnqueueBuffers(alSource));
            queued--;
        }
    }

    private static void decodeLoop() {
        while (running) {
            try {
                if (player == null || player.getPlayingTrack() == null || player.isPaused() || PCM_QUEUE.size() >= 25) {
                    Thread.sleep(20);
                    continue;
                }
                AudioFrame frame = player.provide();
                if (frame != null) {
                    PCM_QUEUE.offer(frame.getData());
                } else {
                    Thread.sleep(15);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Throwable ignored) {}
        }
    }

    private static void queuePcm(int bufferId, byte[] pcmBytes) {
        if (scratchBuffer.capacity() < pcmBytes.length) {
            scratchBuffer = ByteBuffer.allocateDirect(pcmBytes.length).order(ByteOrder.nativeOrder());
        }
        scratchBuffer.clear();
        scratchBuffer.put(pcmBytes);
        scratchBuffer.flip();
        AL10.alBufferData(bufferId, AL10.AL_FORMAT_STEREO16, scratchBuffer, 48000);
        AL10.alSourceQueueBuffers(alSource, bufferId);
    }
}
