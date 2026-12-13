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
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.YoutubeSourceOptions;
import dev.lavalink.youtube.clients.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.openal.AL10;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public final class YouTubeAudioEngine {
    private static final Logger LOGGER = LoggerFactory.getLogger("BeatCraft-Audio");
    private static final int SAMPLE_RATE = 48000;
    private static final AudioDataFormat PCM_FORMAT = new Pcm16AudioDataFormat(2, SAMPLE_RATE, 960, false);
    private static final AudioFormat JAVA_AUDIO_FORMAT = new AudioFormat(SAMPLE_RATE, 16, 2, true, false);
    private static final int AL_BUFFER_COUNT = 8;

    private static AudioPlayerManager manager;
    private static AudioPlayer player;
    private static Thread audioThread;
    private static volatile boolean running = true;

    // OpenAL state
    private static int alSource = 0;
    private static int[] alBuffers = null;
    private static int nextInitialBuffer = 0;
    private static boolean useOpenAl = true;
    private static boolean backendLogged = false;

    // Java Sound fallback state
    private static SourceDataLine line;

    private static volatile float masterVolume = 0.7f;
    private static volatile String activeVideoId = "";
    private static volatile String statusText = "";
    private static volatile SyncStatePayload latestSync = null;
    private static volatile List<TrackInfo> lastSearchResults = List.of();
    private static final Map<PlayMode, SyncStatePayload> viewSyncByMode = new EnumMap<>(PlayMode.class);
    private static volatile JamStatePayload latestJamState = null;
    private static volatile float spatialGain = 1.0f;
    private static boolean wasMutingVanillaMusic = false;

    private YouTubeAudioEngine() {}

    public static void init() {
        running = true;
        manager = new DefaultAudioPlayerManager();
        manager.getConfiguration().setOutputFormat(PCM_FORMAT);
        manager.registerSourceManager(new YoutubeAudioSourceManager(
                new YoutubeSourceOptions().setAllowSearch(true),
                new Ios(), new MWeb(), new TvHtml5Simply(), new AndroidVr(),
                new WebEmbedded(), new Web(), new Music()
        ));
        player = manager.createPlayer();
        player.addListener(new AudioEventAdapter() {
            @Override
            public void onTrackException(AudioPlayer p, AudioTrack track, FriendlyException exception) {
                LOGGER.error("Playback exception for {}", track.getIdentifier(), exception);
                statusText = "Stream error (check log)";
            }

            @Override
            public void onTrackEnd(AudioPlayer p, AudioTrack track, AudioTrackEndReason endReason) {
                if (endReason == AudioTrackEndReason.LOAD_FAILED) {
                    statusText = "Stream failed (check log)";
                }
            }
        });

        audioThread = new Thread(YouTubeAudioEngine::audioLoop, "BeatCraft-Audio");
        audioThread.setDaemon(true);
        audioThread.start();
    }

    public static void stopPlayback() {
        activeVideoId = "";
        statusText = "";
        latestSync = null;
        if (player != null) player.stopTrack();
        flushAudio();
    }

    public static void shutdown() {
        running = false;
        if (audioThread != null) audioThread.interrupt();
        stopPlayback();
        cleanupBackends();
        if (manager != null) manager.shutdown();
    }

    public static float getVolume() { return masterVolume; }

    public static void setVolume(float v) {
        masterVolume = Math.clamp(v, 0f, 1f);
    }

    public static String getStatusText() { return statusText; }
    public static SyncStatePayload getLatestSync() { return latestSync; }
    public static SyncStatePayload getViewSync(PlayMode mode) { return viewSyncByMode.get(mode); }
    public static JamStatePayload getLatestJamState() { return latestJamState; }
    public static void setLatestJamState(JamStatePayload state) { latestJamState = state; }
    public static List<TrackInfo> getLastSearchResults() { return lastSearchResults; }
    public static void setSearchResults(List<TrackInfo> list) { lastSearchResults = list; }

    public static void applySync(SyncStatePayload sync) {
        int idx = Math.clamp(sync.modeOrdinal(), 0, PlayMode.values().length - 1);
        viewSyncByMode.put(PlayMode.values()[idx], sync);
        if (!sync.forPlayback()) {
            return;
        }
        latestSync = sync;
        if (!sync.hasTrack() || sync.currentTrack().videoId().isEmpty()) {
            stopPlayback();
            return;
        }

        player.setPaused(sync.paused());
        if (sync.paused()) {
            flushAudio();
        }

        long elapsed = Math.max(0L, System.currentTimeMillis() - sync.serverEpochMs());
        long targetPos = sync.paused() ? sync.positionMs() : sync.positionMs() + elapsed;

        if (!sync.currentTrack().videoId().equals(activeVideoId)) {
            activeVideoId = sync.currentTrack().videoId();
            statusText = "Buffering...";
            flushAudio();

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
                flushAudio();
            }
        }
    }

    public static void tickClient() {
        Minecraft mc = Minecraft.getInstance();
        SyncStatePayload sync = latestSync;
        boolean shouldMuteVanilla = sync != null && sync.hasTrack() && !sync.paused();

        if (shouldMuteVanilla) {
            mc.getMusicManager().stopPlaying();
            mc.getSoundManager().stop(null, SoundSource.MUSIC);
            mc.getSoundManager().updateSourceVolume(SoundSource.MUSIC, 0.0f);
            wasMutingVanillaMusic = true;
        } else if (wasMutingVanillaMusic) {
            float userMusicVol = mc.options.getSoundSourceVolume(SoundSource.MUSIC);
            mc.getSoundManager().updateSourceVolume(SoundSource.MUSIC, userMusicVol);
            wasMutingVanillaMusic = false;
        }

        if (!shouldMuteVanilla) {
            spatialGain = 1.0f;
            return;
        }

        if (sync.modeOrdinal() == PlayMode.SPEAKER.ordinal() && mc.player != null) {
            BlockPos pos = sync.speakerPos();
            double dist = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
            spatialGain = (float) Math.clamp(1.0 - (dist / 28.0), 0.0, 1.0);
        } else {
            spatialGain = 1.0f;
        }
    }

    private static void flushAudio() {
        if (line != null) line.flush();
        if (alSource != 0) {
            try {
                AL10.alSourceStop(alSource);
                int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
                while (queued-- > 0) {
                    AL10.alSourceUnqueueBuffers(alSource);
                }
                nextInitialBuffer = 0;
            } catch (Throwable ignored) {}
        }
    }

    private static void cleanupBackends() {
        if (line != null) {
            try { line.close(); } catch (Throwable ignored) {}
            line = null;
        }
        if (alSource != 0) {
            try {
                AL10.alSourceStop(alSource);
                AL10.alDeleteSources(alSource);
                if (alBuffers != null) AL10.alDeleteBuffers(alBuffers);
            } catch (Throwable ignored) {}
            alSource = 0;
            alBuffers = null;
        }
    }

    private static boolean initOpenAl() {
        if (alSource != 0) return true;
        try {
            int src = AL10.alGenSources();
            if (src == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) return false;
            int[] bufs = new int[AL_BUFFER_COUNT];
            AL10.alGenBuffers(bufs);
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                AL10.alDeleteSources(src);
                return false;
            }
            AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
            AL10.alSource3f(src, AL10.AL_POSITION, 0f, 0f, 0f);
            alSource = src;
            alBuffers = bufs;
            if (!backendLogged) {
                LOGGER.info("BeatCraft audio backend initialized: OpenAL");
                backendLogged = true;
            }
            return true;
        } catch (Throwable t) {
            LOGGER.warn("OpenAL backend unavailable, falling back to Java Sound: {}", t.getMessage());
            return false;
        }
    }

    private static void ensureLine() throws LineUnavailableException {
        if (line != null && line.isOpen()) return;
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, JAVA_AUDIO_FORMAT);
        line = (SourceDataLine) AudioSystem.getLine(info);
        line.open(JAVA_AUDIO_FORMAT, 16384);
        line.start();
        if (!backendLogged) {
            LOGGER.info("BeatCraft audio backend initialized: Java Sound SourceDataLine");
            backendLogged = true;
        }
    }

    private static void writeOpenAl(byte[] pcm) throws InterruptedException {
        if (!initOpenAl()) {
            useOpenAl = false;
            return;
        }
        AL10.alSourcef(alSource, AL10.AL_GAIN, masterVolume * spatialGain);

        // Unqueue processed buffers
        int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
        while (processed > 0) {
            int buf = AL10.alSourceUnqueueBuffers(alSource);
            fillAndQueue(buf, pcm);
            return;
        }

        // Initial fill if not all buffers queued yet
        if (nextInitialBuffer < AL_BUFFER_COUNT) {
            fillAndQueue(alBuffers[nextInitialBuffer++], pcm);
            return;
        }

        // Wait for a buffer to finish
        while (running) {
            Thread.sleep(5);
            if (AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED) > 0) {
                int buf = AL10.alSourceUnqueueBuffers(alSource);
                fillAndQueue(buf, pcm);
                return;
            }
        }
    }

    private static void fillAndQueue(int buf, byte[] pcm) {
        ByteBuffer direct = ByteBuffer.allocateDirect(pcm.length).order(ByteOrder.nativeOrder());
        direct.put(pcm).flip();
        AL10.alBufferData(buf, AL10.AL_FORMAT_STEREO16, direct, SAMPLE_RATE);
        AL10.alSourceQueueBuffers(alSource, buf);
        if (AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
            AL10.alSourcePlay(alSource);
        }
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
                byte[] data = frame.getData();
                if (useOpenAl) {
                    writeOpenAl(data);
                    if (useOpenAl) continue;
                }
                ensureLine();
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
