package com.beatcraft.client.audio;

import com.beatcraft.network.BeatCraftPayloads.ClientErrorReportPayload;
import com.beatcraft.network.BeatCraftPayloads.JamStatePayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import com.beatcraft.network.BeatCraftPayloads.PlaylistDetailPayload;
import com.beatcraft.network.BeatCraftPayloads.PlaylistSummary;
import com.beatcraft.network.BeatCraftPayloads.PlayMode;
import com.beatcraft.network.BeatCraftPayloads.SyncStatePayload;
import com.beatcraft.network.BeatCraftPayloads.TrackInfo;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class YouTubeAudioEngine {
    private static final Logger LOGGER = LoggerFactory.getLogger("BeatCraft-Audio");
    private static final int SAMPLE_RATE = 48000;
    private static final AudioDataFormat PCM_FORMAT = new Pcm16AudioDataFormat(2, SAMPLE_RATE, 960, false);
    private static final int AL_BUFFER_COUNT = 16;
    private static final Object OPENAL_LOCK = new Object();
    private static final String REMOTE_CIPHER_URL = "https://cipher.kikkia.dev";
    private static final Pattern PLAYER_JS_PATTERN = Pattern.compile("(/s/player/[a-zA-Z0-9_-]+/[^\"\\\\]+?/base\\.js)");
    private static final String MAIN_CHANNEL_KEY = "MAIN";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static AudioPlayerManager manager;
    private static volatile boolean running = true;
    private static volatile boolean nativeDecodersAvailable = false;
    private static final AtomicBoolean backendLogged = new AtomicBoolean(false);
    private static volatile String currentDimensionId = "unknown";

    private static final Map<String, AudioChannel> CHANNELS = new ConcurrentHashMap<>();
    private static final Set<String> MUTED_SOURCES = ConcurrentHashMap.newKeySet();

    private static volatile float masterVolume = 0.7f;
    private static volatile float mixHeadroomScale = 1.0f;
    private static volatile SyncStatePayload latestSync = null;
    private static volatile List<TrackInfo> lastSearchResults = List.of();
    private static volatile List<PlaylistSummary> latestPlaylists = List.of();
    private static volatile PlaylistDetailPayload latestPlaylistDetail = null;
    private static final Map<PlayMode, SyncStatePayload> viewSyncByMode = new ConcurrentHashMap<>();
    private static final Map<String, SyncStatePayload> speakerViewSync = new ConcurrentHashMap<>();
    private static final Map<String, Long> FAILED_RESOLVE_UNTIL_MS = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_REPORTED_ERROR_MS = new ConcurrentHashMap<>();
    private static int clientTickCounter = 0;
    private static volatile JamStatePayload latestJamState = null;
    private static volatile boolean globalSubscribed = false;

    private YouTubeAudioEngine() {}

    private static final class AudioChannel {
        final String key;
        final boolean isSpeaker;
        final BlockPos speakerPos;

        AudioPlayer player;
        Thread audioThread;
        volatile Thread pureJavaThread;

        int alSource = 0;
        int[] alBuffers = null;
        int nextInitialBuffer = 0;
        ByteBuffer directScratch = null;
        SourceDataLine line = null;
        volatile boolean openAlSupported = true;

        final Object audioLock = new Object();
        volatile String dimensionId = "";
        volatile boolean destroyed = false;
        volatile String activeVideoId = "";
        volatile int activeTrackSeq = -1;
        volatile int activeModeOrdinal = -1;
        volatile boolean audioStarted = false;
        final AtomicLong playGeneration = new AtomicLong(0L);
        int openAlFailCount = 0;
        volatile long pureJavaStartEpochMs = 0L;
        volatile long pureJavaOffsetMs = 0L;
        volatile boolean pureJavaFinished = false;
        volatile String statusText = "";
        volatile SyncStatePayload sync = null;
        volatile boolean paused = false;
        volatile float spatialGain = 1.0f;
        volatile float smoothedGain = 0.0f;

        long estimatedPureJavaPosMs() {
            if (paused) return pureJavaOffsetMs;
            return pureJavaOffsetMs + Math.max(0L, System.currentTimeMillis() - pureJavaStartEpochMs);
        }

        AudioChannel(String key, boolean isSpeaker, BlockPos speakerPos) {
            this.key = key;
            this.isSpeaker = isSpeaker;
            this.speakerPos = speakerPos;
            if (nativeDecodersAvailable && manager != null) {
                this.player = manager.createPlayer();
                this.player.addListener(new AudioEventAdapter() {
                    @Override
                    public void onTrackException(AudioPlayer p, AudioTrack track, FriendlyException exception) {
                        LOGGER.error("Playback exception for {} on {}", track.getIdentifier(), key, exception);
                        statusText = "Stream error (check log)";
                        reportClientError(track.getIdentifier(), key, "Lavaplayer playback exception: " + exception.getMessage());
                    }

                    @Override
                    public void onTrackEnd(AudioPlayer p, AudioTrack track, AudioTrackEndReason endReason) {
                        if (endReason == AudioTrackEndReason.LOAD_FAILED) {
                            statusText = "Stream failed (check log)";
                        }
                    }
                });
                this.audioThread = new Thread(this::nativeAudioLoop, "BeatCraft-Audio-" + key);
                this.audioThread.setDaemon(true);
                this.audioThread.start();
            }
        }

        float effectiveGain() {
            if (sync == null) return 0f;
            PlayMode mode = PlayMode.values()[Math.clamp(sync.modeOrdinal(), 0, PlayMode.values().length - 1)];
            if (isSpeaker && !dimensionId.isEmpty()) {
                if (MUTED_SOURCES.contains("SPEAKER:" + dimensionId + ":" + speakerPos.getX() + "," + speakerPos.getY() + "," + speakerPos.getZ())) return 0f;
            } else if (isMuted(mode, speakerPos)) {
                return 0f;
            }
            return masterVolume * spatialGain;
        }

        float targetMixGain() {
            return effectiveGain() * mixHeadroomScale;
        }

        float stepSmoothedGain(float maxStep) {
            if (!audioStarted) {
                smoothedGain = 0.0f;
                return 0.0f;
            }
            float target = targetMixGain();
            float cur = smoothedGain;
            float diff = target - cur;
            if (Math.abs(diff) <= maxStep) {
                smoothedGain = target;
            } else {
                smoothedGain = cur + Math.copySign(maxStep, diff);
            }
            return smoothedGain;
        }

        void updateOpenAlGain() {
            audioStarted = true;
            float gain = stepSmoothedGain(0.05f);
            synchronized (OPENAL_LOCK) {
                if (alSource != 0) {
                    try {
                        if (!AL10.alIsSource(alSource)) {
                            alSource = 0;
                            alBuffers = null;
                            nextInitialBuffer = 0;
                            return;
                        }
                        AL10.alSourcef(alSource, AL10.AL_GAIN, gain);
                    } catch (Throwable ignored) {}
                }
            }
        }

        void stop() {
            activeVideoId = "";
            activeTrackSeq = -1;
            activeModeOrdinal = -1;
            audioStarted = false;
            playGeneration.incrementAndGet();
            statusText = "";
            sync = null;
            paused = false;
            if (player != null) player.stopTrack();
            Thread pj = pureJavaThread;
            if (pj != null) pj.interrupt();
            flushAudio();
        }

        void destroy() {
            destroyed = true;
            stop();
            if (audioThread != null) audioThread.interrupt();
            if (player != null) {
                try { player.destroy(); } catch (Throwable ignored) {}
                player = null;
            }
            cleanupBackends();
        }

        void flushAudio() {
            audioStarted = false;
            smoothedGain = 0.0f;
            synchronized (audioLock) {
                if (line != null) line.flush();
            }
            synchronized (OPENAL_LOCK) {
                if (alSource != 0) {
                    try {
                        if (AL10.alIsSource(alSource)) {
                            AL10.alSourcef(alSource, AL10.AL_GAIN, 0.0f);
                            AL10.alSourceStop(alSource);
                            AL10.alDeleteSources(alSource);
                        }
                        if (alBuffers != null) AL10.alDeleteBuffers(alBuffers);
                    } catch (Throwable ignored) {}
                    alSource = 0;
                    alBuffers = null;
                }
                nextInitialBuffer = 0;
            }
        }

        void cleanupBackends() {
            smoothedGain = 0.0f;
            synchronized (audioLock) {
                if (line != null) {
                    try { line.close(); } catch (Throwable ignored) {}
                    line = null;
                }
            }
            synchronized (OPENAL_LOCK) {
                if (alSource != 0) {
                    try {
                        if (AL10.alIsSource(alSource)) {
                            AL10.alSourcef(alSource, AL10.AL_GAIN, 0.0f);
                            AL10.alSourceStop(alSource);
                            AL10.alDeleteSources(alSource);
                        }
                        if (alBuffers != null) AL10.alDeleteBuffers(alBuffers);
                    } catch (Throwable ignored) {}
                    alSource = 0;
                    alBuffers = null;
                }
            }
        }

        private boolean initOpenAl() {
            if (destroyed) return false;
            if (alSource != 0) {
                if (AL10.alIsSource(alSource)) return true;
                alSource = 0;
                alBuffers = null;
                nextInitialBuffer = 0;
            }
            try {
                AL10.alGetError();
                int src = AL10.alGenSources();
                if (src == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
                    if (src != 0) AL10.alDeleteSources(src);
                    return false;
                }
                int[] bufs = new int[AL_BUFFER_COUNT];
                AL10.alGenBuffers(bufs);
                if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                    AL10.alDeleteSources(src);
                    return false;
                }
                AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
                AL10.alSource3f(src, AL10.AL_POSITION, 0f, 0f, 0f);
                AL10.alSourcef(src, AL10.AL_GAIN, 0.0f);
                alSource = src;
                alBuffers = bufs;
                openAlFailCount = 0;
                if (backendLogged.compareAndSet(false, true)) {
                    LOGGER.info("BeatCraft audio backend initialized: OpenAL (multi-channel)");
                }
                return true;
            } catch (LinkageError e) {
                LOGGER.warn("OpenAL native library unavailable, falling back to Java Sound: {}", e.getMessage());
                openAlSupported = false;
                return false;
            } catch (Throwable t) {
                return false;
            }
        }

        private void ensureLine(int sampleRate, int channels) throws LineUnavailableException {
            if (line != null && line.isOpen()) {
                AudioFormat cur = line.getFormat();
                if ((int) cur.getSampleRate() == sampleRate && cur.getChannels() == channels) {
                    return;
                }
                line.close();
                line = null;
            }
            AudioFormat fmt = new AudioFormat(sampleRate, 16, channels, true, false);
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
            line = (SourceDataLine) AudioSystem.getLine(info);
            line.open(fmt, 16384);
            line.start();
        }

        private void writeOpenAl(byte[] pcm, int sampleRate, int channels, long gen) throws InterruptedException {
            while (running && !destroyed && gen == playGeneration.get() && !paused) {
                boolean ready;
                synchronized (OPENAL_LOCK) {
                    if (!running || destroyed || gen != playGeneration.get() || paused) return;
                    ready = initOpenAl();
                    if (ready) {
                        audioStarted = true;
                        AL10.alSourcef(alSource, AL10.AL_GAIN, stepSmoothedGain(0.03f));
                        int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
                        if (processed > 0) {
                            int buf = AL10.alSourceUnqueueBuffers(alSource);
                            fillAndQueue(buf, pcm, sampleRate, channels);
                            return;
                        }
                        if (nextInitialBuffer < AL_BUFFER_COUNT) {
                            fillAndQueue(alBuffers[nextInitialBuffer++], pcm, sampleRate, channels);
                            return;
                        }
                    } else {
                        openAlFailCount++;
                        if (openAlFailCount >= 20) {
                            openAlSupported = false;
                            return;
                        }
                    }
                }
                if (!openAlSupported) return;
                Thread.sleep(ready ? 8 : 100);
            }
        }

        private void fillAndQueue(int buf, byte[] pcm, int sampleRate, int channels) {
            if (directScratch == null || directScratch.capacity() < pcm.length) {
                directScratch = ByteBuffer.allocateDirect(Math.max(pcm.length, 8192)).order(ByteOrder.nativeOrder());
            }
            directScratch.clear();
            directScratch.put(pcm).flip();
            ByteBuffer direct = directScratch;
            int format = (channels == 1) ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
            AL10.alBufferData(buf, format, direct, sampleRate);
            AL10.alSourceQueueBuffers(alSource, buf);
            if (AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING
                    && (nextInitialBuffer >= 3 || AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED) >= 3)) {
                AL10.alSourcePlay(alSource);
            }
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                try {
                    AL10.alSourceStop(alSource);
                    AL10.alDeleteSources(alSource);
                    if (alBuffers != null) AL10.alDeleteBuffers(alBuffers);
                } catch (Throwable ignored) {}
                alSource = 0;
                alBuffers = null;
                nextInitialBuffer = 0;
            }
        }

        void ensureOpenAlPlaying() {
            synchronized (OPENAL_LOCK) {
                if (alSource != 0 && AL10.alIsSource(alSource)
                        && AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED) > 0
                        && AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
                    AL10.alSourcePlay(alSource);
                }
            }
        }

        void writePcm(byte[] data, int sampleRate, int channels, long gen) throws InterruptedException, LineUnavailableException {
            if (openAlSupported) {
                writeOpenAl(data, sampleRate, channels, gen);
                if (openAlSupported) return;
            }
            SourceDataLine localLine;
            synchronized (audioLock) {
                if (destroyed || gen != playGeneration.get()) return;
                ensureLine(sampleRate, channels);
                localLine = line;
            }
            if (localLine == null) return;
            float gain = stepSmoothedGain(0.05f);
            try {
                if (gain < 0.999f) {
                    byte[] scaled = new byte[data.length];
                    for (int i = 0; i + 1 < data.length; i += 2) {
                        short sample = (short) ((data[i] & 0xFF) | (data[i + 1] << 8));
                        int adj = Math.clamp((int) (sample * gain), Short.MIN_VALUE, Short.MAX_VALUE);
                        scaled[i] = (byte) (adj & 0xFF);
                        scaled[i + 1] = (byte) ((adj >> 8) & 0xFF);
                    }
                    localLine.write(scaled, 0, scaled.length);
                } else {
                    localLine.write(data, 0, data.length);
                }
            } catch (IllegalStateException ignored) {}
        }

        private void nativeAudioLoop() {
            while (running && !destroyed) {
                try {
                    AudioPlayer p = player;
                    if (p == null || p.getPlayingTrack() == null || p.isPaused()) {
                        Thread.sleep(25);
                        continue;
                    }
                    long gen = playGeneration.get();
                    AudioFrame frame = p.provide();
                    if (frame == null) {
                        Thread.sleep(10);
                        continue;
                    }
                    if (gen == playGeneration.get() && !destroyed) {
                        writePcm(frame.getData(), SAMPLE_RATE, 2, gen);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable t) {
                    LOGGER.error("Audio output error on {}", key, t);
                    try { Thread.sleep(200); } catch (InterruptedException ignored) { break; }
                }
            }
        }
    }

    public static void init() {
        running = true;
        try {
            Class.forName("com.sedmelluq.discord.lavaplayer.natives.aac.AacDecoderLibrary")
                    .getMethod("getInstance")
                    .invoke(null);
            nativeDecodersAvailable = true;
            LOGGER.info("BeatCraft native Lavaplayer decoders available");
        } catch (Throwable t) {
            nativeDecodersAvailable = false;
            LOGGER.warn("Native Lavaplayer decoders unavailable ({}); using Pure-Java AAC/MP4 engine", t.getMessage());
        }

        if (nativeDecodersAvailable) {
            manager = new DefaultAudioPlayerManager();
            manager.getConfiguration().setOutputFormat(PCM_FORMAT);
            YoutubeSourceOptions ytOptions = new YoutubeSourceOptions()
                    .setAllowSearch(true)
                    .setRemoteCipher(REMOTE_CIPHER_URL + "/", "", "beatcraft");
            manager.registerSourceManager(new YoutubeAudioSourceManager(
                    ytOptions,
                    new MWeb(), new TvHtml5Simply(), new AndroidVr(), new Ios(),
                    new WebEmbedded(), new Web(), new Music()
            ));
        }
    }

    public static void stopPlayback() {
        latestSync = null;
        globalSubscribed = false;
        currentDimensionId = "unknown";
        viewSyncByMode.clear();
        speakerViewSync.clear();
        MUTED_SOURCES.clear();
        FAILED_RESOLVE_UNTIL_MS.clear();
        LAST_REPORTED_ERROR_MS.clear();
        latestJamState = null;
        lastSearchResults = List.of();
        latestPlaylists = List.of();
        latestPlaylistDetail = null;
        for (AudioChannel ch : CHANNELS.values()) {
            ch.destroy();
        }
        CHANNELS.clear();
    }

    public static void shutdown() {
        running = false;
        stopPlayback();
        if (manager != null) manager.shutdown();
    }

    public static float getVolume() { return masterVolume; }

    public static void setVolume(float v) {
        masterVolume = Math.clamp(v, 0f, 1f);
        for (AudioChannel ch : CHANNELS.values()) {
            ch.updateOpenAlGain();
        }
    }

    private static String currentDimId() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            currentDimensionId = mc.level.dimension().identifier().toString();
        }
        return currentDimensionId;
    }

    private static String muteKey(PlayMode mode, BlockPos speakerPos) {
        if (mode == PlayMode.SPEAKER && speakerPos != null) {
            return "SPEAKER:" + currentDimId() + ":" + speakerPos.getX() + "," + speakerPos.getY() + "," + speakerPos.getZ();
        }
        return "MODE:" + mode.name();
    }

    public static boolean isMuted(PlayMode mode, BlockPos speakerPos) {
        return MUTED_SOURCES.contains(muteKey(mode, speakerPos));
    }

    public static void toggleMute(PlayMode mode, BlockPos speakerPos) {
        String key = muteKey(mode, speakerPos);
        if (!MUTED_SOURCES.remove(key)) {
            MUTED_SOURCES.add(key);
        }
        for (AudioChannel ch : CHANNELS.values()) {
            ch.updateOpenAlGain();
        }
    }

    public static String getStatusText() {
        AudioChannel main = CHANNELS.get(MAIN_CHANNEL_KEY);
        return (main != null) ? main.statusText : "";
    }

    public static String getSpeakerStatusText(BlockPos pos) {
        AudioChannel sp = CHANNELS.get(muteKey(PlayMode.SPEAKER, pos));
        return (sp != null) ? sp.statusText : "";
    }

    public static SyncStatePayload getLatestSync() { return latestSync; }
    public static SyncStatePayload getMainSync() {
        AudioChannel main = CHANNELS.get(MAIN_CHANNEL_KEY);
        return (main != null && main.sync != null) ? main.sync : latestSync;
    }
    public static boolean isGlobalSubscribed() { return globalSubscribed; }

    public static int getActiveChannelCount() {
        int count = 0;
        for (AudioChannel ch : CHANNELS.values()) {
            if (ch.sync != null && ch.sync.hasTrack() && !ch.paused && ch.effectiveGain() > 0.001f) {
                count++;
            }
        }
        return count;
    }

    public static SyncStatePayload getPrimaryPlayingSync() {
        AudioChannel main = CHANNELS.get(MAIN_CHANNEL_KEY);
        if (main != null && main.sync != null && main.sync.hasTrack() && !main.paused && main.effectiveGain() > 0.001f) {
            return main.sync;
        }
        AudioChannel bestSpeaker = null;
        for (AudioChannel ch : CHANNELS.values()) {
            if (ch.isSpeaker && ch.sync != null && ch.sync.hasTrack() && !ch.paused && ch.effectiveGain() > 0.001f) {
                if (bestSpeaker == null || ch.spatialGain > bestSpeaker.spatialGain) {
                    bestSpeaker = ch;
                }
            }
        }
        if (bestSpeaker != null) return bestSpeaker.sync;
        return (main != null && main.sync != null && main.sync.hasTrack()) ? main.sync : null;
    }

    public static SyncStatePayload getViewSync(PlayMode mode) { return viewSyncByMode.get(mode); }
    public static SyncStatePayload getSpeakerViewSync(BlockPos pos) {
        return pos != null ? speakerViewSync.get(muteKey(PlayMode.SPEAKER, pos)) : null;
    }
    public static void clearJamViewSync() { viewSyncByMode.remove(PlayMode.JAM); }
    public static JamStatePayload getLatestJamState() { return latestJamState; }
    public static void setLatestJamState(JamStatePayload state) { latestJamState = state; }
    public static List<TrackInfo> getLastSearchResults() { return lastSearchResults; }
    public static void setSearchResults(List<TrackInfo> list) { lastSearchResults = list; }
    public static List<PlaylistSummary> getLatestPlaylists() { return latestPlaylists; }
    public static void setLatestPlaylists(List<PlaylistSummary> list) { latestPlaylists = list; }
    public static PlaylistDetailPayload getLatestPlaylistDetail() { return latestPlaylistDetail; }
    public static void setLatestPlaylistDetail(PlaylistDetailPayload detail) { latestPlaylistDetail = detail; }

    public static void applySync(SyncStatePayload sync) {
        int idx = Math.clamp(sync.modeOrdinal(), 0, PlayMode.values().length - 1);
        PlayMode mode = PlayMode.values()[idx];
        if (mode != PlayMode.SPEAKER) {
            globalSubscribed = sync.globalSubscribed();
            viewSyncByMode.put(mode, sync);
        } else if (sync.speakerPos() != null) {
            speakerViewSync.put(muteKey(PlayMode.SPEAKER, sync.speakerPos()), sync);
        }
        if (!sync.forPlayback()) {
            return;
        }

        boolean isSpeaker = (mode == PlayMode.SPEAKER);
        String channelKey = isSpeaker ? muteKey(PlayMode.SPEAKER, sync.speakerPos()) : MAIN_CHANNEL_KEY;

        if (!isSpeaker) {
            latestSync = sync;
        }

        if (!sync.hasTrack() || sync.currentTrack().videoId().isEmpty()) {
            AudioChannel ch = CHANNELS.remove(channelKey);
            if (ch != null) ch.destroy();
            if (isSpeaker && sync.speakerPos() != null) {
                var cit = CHANNELS.entrySet().iterator();
                while (cit.hasNext()) {
                    AudioChannel other = cit.next().getValue();
                    if (other.isSpeaker && sync.speakerPos().equals(other.speakerPos)) {
                        other.destroy();
                        cit.remove();
                    }
                }
            }
            if (!isSpeaker) {
                latestSync = null;
            }
            return;
        }

        if (isSpeaker) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) return;
            double distSq = mc.player.distanceToSqr(
                    sync.speakerPos().getX() + 0.5, sync.speakerPos().getY() + 0.5, sync.speakerPos().getZ() + 0.5);
            if (distSq > 46.0 * 46.0 && !CHANNELS.containsKey(channelKey)) {
                return;
            }
        }

        AudioChannel ch = CHANNELS.computeIfAbsent(channelKey, k -> new AudioChannel(k, isSpeaker, sync.speakerPos()));
        ch.sync = sync;
        if (isSpeaker) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != null) {
                ch.dimensionId = mc.level.dimension().identifier().toString();
            }
            updateChannelSpatialGain(ch, mc);
        } else {
            ch.spatialGain = 1.0f;
        }

        long elapsed = Math.clamp(System.currentTimeMillis() - sync.serverEpochMs(), 0L, 5000L);
        long targetPos = sync.paused() ? sync.positionMs() : sync.positionMs() + elapsed;

        boolean trackChanged = !sync.currentTrack().videoId().equals(ch.activeVideoId)
                || sync.trackSeq() != ch.activeTrackSeq
                || (!isSpeaker && sync.modeOrdinal() != ch.activeModeOrdinal);

        if (!nativeDecodersAvailable) {
            boolean wasPaused = ch.paused;
            ch.paused = sync.paused();
            if (sync.paused()) {
                ch.pureJavaOffsetMs = sync.positionMs();
                ch.flushAudio();
            } else if (wasPaused) {
                ch.pureJavaOffsetMs = targetPos;
                ch.pureJavaStartEpochMs = System.currentTimeMillis();
            }

            boolean loopedRestart = ch.pureJavaFinished && !sync.paused() && sync.positionMs() < 5000L;
            if (trackChanged || loopedRestart) {
                String vid = sync.currentTrack().videoId();
                long retryAt = FAILED_RESOLVE_UNTIL_MS.getOrDefault(vid, 0L);
                if (System.currentTimeMillis() >= retryAt) {
                    ch.activeTrackSeq = sync.trackSeq();
            ch.activeModeOrdinal = sync.modeOrdinal();
                    ch.activeModeOrdinal = sync.modeOrdinal();
                    startPureJavaTrack(ch, vid, targetPos);
                }
            }
            return;
        }

        if (ch.player == null) return;
        ch.paused = sync.paused();
        ch.player.setPaused(sync.paused());
        if (sync.paused()) {
            ch.flushAudio();
        }

        if (trackChanged) {
            String vid = sync.currentTrack().videoId();
            long retryAt = FAILED_RESOLVE_UNTIL_MS.getOrDefault(vid, 0L);
            if (System.currentTimeMillis() < retryAt) {
                return;
            }
            ch.activeVideoId = vid;
            ch.activeTrackSeq = sync.trackSeq();
            final long gen = ch.playGeneration.incrementAndGet();
            ch.statusText = "Buffering...";
            ch.flushAudio();

            final String requestedId = vid;
            String url = "https://www.youtube.com/watch?v=" + requestedId;
            manager.loadItem(url, new AudioLoadResultHandler() {
                @Override
                public void trackLoaded(AudioTrack track) {
                    if (ch.destroyed || gen != ch.playGeneration.get() || !requestedId.equals(ch.activeVideoId)) return;
                    SyncStatePayload latest = ch.sync;
                    long livePos = (latest != null)
                            ? (latest.paused() ? latest.positionMs() : latest.positionMs() + Math.clamp(System.currentTimeMillis() - latest.serverEpochMs(), 0L, 10000L))
                            : targetPos;
                    if (livePos > 1200 && track.isSeekable()) {
                        track.setPosition(livePos);
                    }
                    ch.statusText = "";
                    ch.player.playTrack(track);
                    LOGGER.info("Now playing on {}: {}", channelKey, track.getInfo().title);
                }
                @Override public void playlistLoaded(AudioPlaylist playlist) {}
                @Override public void noMatches() {
                    if (gen == ch.playGeneration.get() && requestedId.equals(ch.activeVideoId)) {
                        ch.statusText = "Stream unavailable";
                        reportClientError(requestedId, channelKey, "Lavaplayer noMatches");
                        ch.activeVideoId = "";
                        FAILED_RESOLVE_UNTIL_MS.put(requestedId, System.currentTimeMillis() + 10000L);
                    }
                }
                @Override public void loadFailed(FriendlyException exception) {
                    LOGGER.error("Failed to load YouTube audio on {} for {}", channelKey, requestedId, exception);
                    if (gen == ch.playGeneration.get() && requestedId.equals(ch.activeVideoId)) {
                        ch.statusText = "Load failed (check log)";
                        reportClientError(requestedId, channelKey, "Lavaplayer loadFailed: " + exception.getMessage());
                        ch.activeVideoId = "";
                        FAILED_RESOLVE_UNTIL_MS.put(requestedId, System.currentTimeMillis() + 10000L);
                    }
                }
            });
        } else {
            AudioTrack current = ch.player.getPlayingTrack();
            if (current != null && current.isSeekable() && Math.abs(current.getPosition() - targetPos) > 1500L) {
                current.setPosition(targetPos);
                ch.flushAudio();
            }
        }
    }

    private static void startPureJavaTrack(AudioChannel ch, String videoId, long initialTargetPosMs) {
        ch.activeVideoId = videoId;
        ch.pureJavaFinished = false;
        ch.pureJavaOffsetMs = initialTargetPosMs;
        ch.pureJavaStartEpochMs = System.currentTimeMillis();
        final long gen = ch.playGeneration.incrementAndGet();
        ch.statusText = "Buffering...";
        ch.flushAudio();

        Thread prev = ch.pureJavaThread;
        if (prev != null) prev.interrupt();

        Thread t = new Thread(() -> runPureJavaTrack(ch, videoId, initialTargetPosMs, gen),
                "BeatCraft-PureJava-" + ch.key + "-" + videoId);
        t.setDaemon(true);
        ch.pureJavaThread = t;
        t.start();
    }

    private static void runPureJavaTrack(AudioChannel ch, String videoId, long initialTargetPosMs, long gen) {
        Path tempFile = null;
        try {
            StringBuilder diag = new StringBuilder();
            List<StreamCandidate> candidates = resolvePureJavaStreamUrls(videoId, ch, gen, diag);
            LOGGER.info("Pure-Java [{}] resolved {} stream candidates for {}", ch.key, candidates.size(), videoId);
            if (candidates.isEmpty()) {
                if (gen == ch.playGeneration.get()) {
                    ch.statusText = "Stream unavailable";
                    ch.activeVideoId = "";
                    FAILED_RESOLVE_UNTIL_MS.put(videoId, System.currentTimeMillis() + 10000L);
                    String summary = diag.length() > 0 ? diag.toString() : "no stream candidates";
                    reportClientError(videoId, ch.key, "0 stream candidates: " + summary);
                }
                return;
            }

            tempFile = Files.createTempFile("beatcraft-" + videoId + "-", ".m4a");
            boolean downloaded = false;
            for (StreamCandidate cand : candidates) {
                if (!running || gen != ch.playGeneration.get()) return;
                if (downloadToFile(cand, tempFile, ch, gen)) {
                    downloaded = true;
                    break;
                }
            }

            if (!downloaded || !running || gen != ch.playGeneration.get()) {
                if (gen == ch.playGeneration.get() && running) {
                    ch.statusText = "Stream download failed";
                    ch.activeVideoId = "";
                    reportClientError(videoId, ch.key, "Stream download failed (HTTP/network)");
                    FAILED_RESOLVE_UNTIL_MS.put(videoId, System.currentTimeMillis() + 10000L);
                }
                return;
            }

            try (AudioInputStream encoded = AudioSystem.getAudioInputStream(tempFile.toFile())) {
                AudioFormat base = encoded.getFormat();
                float sr = base.getSampleRate() > 0 ? base.getSampleRate() : 44100f;
                int channels = base.getChannels() > 0 ? base.getChannels() : 2;
                AudioFormat[] targets = AudioSystem.getTargetFormats(AudioFormat.Encoding.PCM_SIGNED, base);
                AudioFormat pcmFormat = (targets != null && targets.length > 0)
                        ? targets[0]
                        : new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sr, 16, channels, channels * 2, sr, true);

                try (AudioInputStream pcmStream = AudioSystem.getAudioInputStream(pcmFormat, encoded)) {
                    ch.statusText = "";
                    int sampleRate = Math.round(pcmFormat.getSampleRate() > 0 ? pcmFormat.getSampleRate() : sr);
                    int outChannels = pcmFormat.getChannels() > 0 ? pcmFormat.getChannels() : channels;
                    boolean bigEndian = pcmFormat.isBigEndian();
                    LOGGER.info("Pure-Java [{}] AAC playback started for {} ({} Hz, {} ch)", ch.key, videoId, sampleRate, outChannels);

                    int frameSize = Math.max(2, outChannels * 2);
                    int targetChunkBytes = 16384 - (16384 % frameSize);
                    byte[] buf = new byte[targetChunkBytes];
                    int carry = 0;
                    SyncStatePayload latest = ch.sync;
                    long liveTargetPosMs = (latest != null)
                            ? (latest.paused() ? latest.positionMs() : latest.positionMs() + Math.clamp(System.currentTimeMillis() - latest.serverEpochMs(), 0L, 10000L))
                            : initialTargetPosMs;
                    double decodedMs = 0.0;
                    while (running && !ch.destroyed && gen == ch.playGeneration.get()) {
                        while (running && !ch.destroyed && gen == ch.playGeneration.get() && ch.paused) {
                            Thread.sleep(30);
                        }
                        if (!running || ch.destroyed || gen != ch.playGeneration.get()) break;

                        int total = carry;
                        boolean eof = false;
                        while (total < buf.length) {
                            int r = pcmStream.read(buf, total, buf.length - total);
                            if (r == -1) {
                                eof = true;
                                break;
                            }
                            if (r > 0) total += r;
                        }
                        int aligned = total - (total % frameSize);
                        if (aligned > 0) {
                            double chunkMs = (aligned / (double) frameSize) * 1000.0 / Math.max(1, sampleRate);
                            decodedMs += chunkMs;
                            if (decodedMs >= liveTargetPosMs) {
                                byte[] chunk = Arrays.copyOf(buf, aligned);
                                if (bigEndian) {
                                    for (int i = 0; i + 1 < chunk.length; i += 2) {
                                        byte tmp = chunk[i];
                                        chunk[i] = chunk[i + 1];
                                        chunk[i + 1] = tmp;
                                    }
                                }
                                ch.writePcm(chunk, sampleRate, outChannels, gen);
                            }
                        }
                        carry = total - aligned;
                        if (carry > 0) {
                            System.arraycopy(buf, aligned, buf, 0, carry);
                        }
                        if (eof) break;
                    }
                    if (running && gen == ch.playGeneration.get()) {
                        ch.ensureOpenAlPlaying();
                        ch.pureJavaFinished = true;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            if (gen == ch.playGeneration.get()) {
                LOGGER.error("Pure-Java [{}] playback error for {}", ch.key, videoId, t);
                ch.statusText = "Audio error (check log)";
                reportClientError(videoId, ch.key, "Pure-Java playback error: " + t.toString());
                ch.activeVideoId = "";
                FAILED_RESOLVE_UNTIL_MS.put(videoId, System.currentTimeMillis() + 10000L);
            }
        } finally {
            if (tempFile != null) {
                try { Files.deleteIfExists(tempFile); } catch (Throwable ignored) {}
            }
        }
    }

    private static void reportClientError(String videoId, String sourceKey, String errorSummary) {
        try {
            if (errorSummary == null || errorSummary.isBlank()) return;
            long now = System.currentTimeMillis();
            String key = (videoId == null ? "" : videoId) + "|" + errorSummary;
            Long prev = LAST_REPORTED_ERROR_MS.get(key);
            if (prev != null && now - prev < 25_000L) return;
            if (LAST_REPORTED_ERROR_MS.size() > 128) LAST_REPORTED_ERROR_MS.clear();
            LAST_REPORTED_ERROR_MS.put(key, now);

            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getConnection() != null) {
                mc.execute(() -> {
                    if (mc.getConnection() != null) {
                        ClientPlayNetworking.send(new ClientErrorReportPayload(
                                videoId == null ? "" : videoId,
                                sourceKey == null ? "" : sourceKey,
                                errorSummary
                        ));
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private record StreamCandidate(String clientName, String url, String userAgent, String origin) {}

    private static List<StreamCandidate> resolvePureJavaStreamUrls(String videoId, AudioChannel ch, long gen, StringBuilder diag) throws InterruptedException {
        List<StreamCandidate> results = new ArrayList<>();
        String playerUrl = null;
        Integer sts = null;
        try {
            playerUrl = fetchPlayerJsUrl(videoId);
            if (playerUrl != null) {
                sts = callRemoteGetSts(playerUrl);
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("Failed to fetch playerUrl/sts for {}: {}", videoId, e.getMessage());
        }
        if (!running || gen != ch.playGeneration.get()) return results;

        // 1. MWEB + sts + remote cipher
        try {
            JsonObject ctx = new JsonObject();
            ctx.addProperty("clientName", "MWEB");
            ctx.addProperty("clientVersion", "2.20250219.01.00");
            ctx.addProperty("osName", "Android");
            ctx.addProperty("osVersion", "13");
            String ua = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36";
            collectStreamsFromPlayer("MWEB", videoId, ctx, ua, "https://m.youtube.com", playerUrl, sts, null, results, diag);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("MWEB player fetch failed: {}", e.toString()); if (diag.length() > 0) diag.append("; "); diag.append("MWEB:").append(e.getClass().getSimpleName());
        }
        if (!running || gen != ch.playGeneration.get()) return results;

        // 2. TVHTML5_SIMPLY_EMBEDDED_PLAYER + sts + remote cipher
        try {
            JsonObject ctx = new JsonObject();
            ctx.addProperty("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER");
            ctx.addProperty("clientVersion", "2.0");
            JsonObject thirdParty = new JsonObject();
            thirdParty.addProperty("embedUrl", "https://www.youtube.com/");
            String ua = "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/6.0 TV Safari/538.1";
            collectStreamsFromPlayer("TVHTML5", videoId, ctx, ua, "https://www.youtube.com", playerUrl, sts, thirdParty, results, diag);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("TVHTML5 player fetch failed: {}", e.toString()); if (diag.length() > 0) diag.append("; "); diag.append("TVHTML5:").append(e.getClass().getSimpleName());
        }
        if (!running || gen != ch.playGeneration.get()) return results;

        // 3. ANDROID_VR
        try {
            JsonObject ctx = new JsonObject();
            ctx.addProperty("clientName", "ANDROID_VR");
            ctx.addProperty("clientVersion", "1.60.19");
            ctx.addProperty("androidSdkVersion", 32);
            ctx.addProperty("osName", "Android");
            ctx.addProperty("osVersion", "12");
            ctx.addProperty("deviceMake", "Oculus");
            ctx.addProperty("deviceModel", "Quest 3");
            String ua = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
            collectStreamsFromPlayer("ANDROID_VR", videoId, ctx, ua, null, playerUrl, null, null, results, diag);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("ANDROID_VR player fetch failed: {}", e.toString()); if (diag.length() > 0) diag.append("; "); diag.append("VR:").append(e.getClass().getSimpleName());
        }
        if (!running || gen != ch.playGeneration.get() || !results.isEmpty()) return results;

        // 4. IOS fallback
        try {
            JsonObject ctx = new JsonObject();
            ctx.addProperty("clientName", "IOS");
            ctx.addProperty("clientVersion", "20.10.4");
            ctx.addProperty("deviceMake", "Apple");
            ctx.addProperty("deviceModel", "iPhone16,2");
            ctx.addProperty("osName", "iPhone");
            ctx.addProperty("osVersion", "18.3.2.22D82");
            String ua = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
            collectStreamsFromPlayer("IOS", videoId, ctx, ua, null, playerUrl, null, null, results, diag);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("IOS player fetch failed: {}", e.toString()); if (diag.length() > 0) diag.append("; "); diag.append("IOS:").append(e.getClass().getSimpleName());
        }

        return results;
    }

    private static String fetchPlayerJsUrl(String videoId) throws Exception {
        for (String pageUrl : List.of(
                "https://www.youtube.com/watch?v=" + videoId,
                "https://www.youtube.com/embed/" + videoId
        )) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(pageUrl))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            Matcher m = PLAYER_JS_PATTERN.matcher(resp.body());
            if (m.find()) {
                return "https://www.youtube.com" + m.group(1);
            }
        }
        return null;
    }

    private static void collectStreamsFromPlayer(String name, String videoId, JsonObject clientCtx, String userAgent,
                                                 String origin, String playerUrl, Integer sts, JsonObject thirdParty,
                                                 List<StreamCandidate> out, StringBuilder diag) throws Exception {
        JsonObject root = new JsonObject();
        JsonObject context = new JsonObject();
        context.add("client", clientCtx);
        if (thirdParty != null) context.add("thirdParty", thirdParty);
        root.add("context", context);
        root.addProperty("videoId", videoId);
        root.addProperty("contentCheckOk", true);
        root.addProperty("racyCheckOk", true);
        if (sts != null) {
            JsonObject cpc = new JsonObject();
            cpc.addProperty("signatureTimestamp", sts);
            JsonObject pc = new JsonObject();
            pc.add("contentPlaybackContext", cpc);
            root.add("playbackContext", pc);
        }

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create("https://www.youtube.com/youtubei/v1/player?prettyPrint=false"))
                .header("Content-Type", "application/json")
                .header("User-Agent", userAgent);
        if (origin != null) {
            reqBuilder.header("Origin", origin).header("Referer", origin + "/");
        }
        HttpRequest req = reqBuilder.timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(root.toString())).build();

        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            LOGGER.warn("Pure-Java {} player HTTP {} for {}", name, resp.statusCode(), videoId);
            if (diag != null) { if (diag.length() > 0) diag.append("; "); diag.append(name).append(":HTTP ").append(resp.statusCode()); }
            return;
        }

        JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
        if (!json.has("streamingData")) {
            String status = "";
            String reason = "";
            if (json.has("playabilityStatus") && json.get("playabilityStatus").isJsonObject()) {
                JsonObject ps = json.getAsJsonObject("playabilityStatus");
                status = ps.has("status") ? ps.get("status").getAsString() : "";
                reason = ps.has("reason") ? ps.get("reason").getAsString() : "";
            }
            LOGGER.warn("Pure-Java {} returned no streamingData for {} (status={}, reason={})", name, videoId, status, reason);
            if (diag != null) { if (diag.length() > 0) diag.append("; "); diag.append(name).append(":").append(status).append(reason.isEmpty() ? "" : "(" + reason + ")"); }
            return;
        }
        JsonObject streaming = json.getAsJsonObject("streamingData");

        List<JsonObject> mp4Audio = new ArrayList<>();
        List<JsonObject> mp4Muxed = new ArrayList<>();

        if (streaming.has("adaptiveFormats")) {
            JsonArray arr = streaming.getAsJsonArray("adaptiveFormats");
            for (JsonElement el : arr) {
                JsonObject f = el.getAsJsonObject();
                String mime = f.has("mimeType") ? f.get("mimeType").getAsString() : "";
                int itag = f.has("itag") ? f.get("itag").getAsInt() : 0;
                if (itag == 140 || mime.startsWith("audio/mp4")) {
                    if (itag == 140) mp4Audio.add(0, f);
                    else mp4Audio.add(f);
                }
            }
        }
        if (streaming.has("formats")) {
            JsonArray arr = streaming.getAsJsonArray("formats");
            for (JsonElement el : arr) {
                JsonObject f = el.getAsJsonObject();
                String mime = f.has("mimeType") ? f.get("mimeType").getAsString() : "";
                if (mime.startsWith("video/mp4")) {
                    mp4Muxed.add(f);
                }
            }
        }

        List<JsonObject> ordered = new ArrayList<>();
        ordered.addAll(mp4Audio);
        ordered.addAll(mp4Muxed);

        for (JsonObject f : ordered) {
            String resolved = resolveFormatUrl(f, playerUrl);
            if (resolved != null && !resolved.isEmpty()) {
                out.add(new StreamCandidate(name, resolved, userAgent, origin));
            }
        }
    }

    private static String resolveFormatUrl(JsonObject f, String playerUrl) {
        if (f.has("url")) {
            String direct = f.get("url").getAsString();
            if (playerUrl != null && (direct.contains("&n=") || direct.contains("?n="))) {
                String deciphered = callRemoteResolveUrl(direct, playerUrl, null, null);
                return deciphered != null ? deciphered : direct;
            }
            return direct;
        }
        if (f.has("signatureCipher") && playerUrl != null) {
            String cipher = f.get("signatureCipher").getAsString();
            String rawUrl = null;
            String s = null;
            String sp = "sig";
            for (String part : cipher.split("&")) {
                int eq = part.indexOf('=');
                if (eq <= 0) continue;
                String k = part.substring(0, eq);
                String v = URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
                if ("url".equals(k)) rawUrl = v;
                else if ("s".equals(k)) s = v;
                else if ("sp".equals(k)) sp = v;
            }
            if (rawUrl != null) {
                return callRemoteResolveUrl(rawUrl, playerUrl, s, sp);
            }
        }
        return null;
    }

    private static Integer callRemoteGetSts(String playerUrl) {
        try {
            JsonObject body = new JsonObject();
            body.addProperty("player_url", playerUrl);
            HttpRequest req = HttpRequest.newBuilder(URI.create(REMOTE_CIPHER_URL + "/get_sts"))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "beatcraft")
                    .timeout(Duration.ofSeconds(12))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject obj = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (obj.has("sts")) {
                    return Integer.parseInt(obj.get("sts").getAsString());
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Remote cipher /get_sts failed: {}", e.toString());
        }
        return null;
    }

    private static String callRemoteResolveUrl(String streamUrl, String playerUrl, String encryptedSig, String sigKey) {
        try {
            JsonObject body = new JsonObject();
            body.addProperty("stream_url", streamUrl);
            body.addProperty("player_url", playerUrl);
            if (encryptedSig != null) body.addProperty("encrypted_signature", encryptedSig);
            if (sigKey != null) body.addProperty("signature_key", sigKey);

            HttpRequest req = HttpRequest.newBuilder(URI.create(REMOTE_CIPHER_URL + "/resolve_url"))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "beatcraft")
                    .timeout(Duration.ofSeconds(12))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject obj = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (obj.has("resolved_url")) {
                    return obj.get("resolved_url").getAsString();
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Remote cipher resolve_url failed: {}", e.toString());
        }
        return null;
    }

    private static boolean downloadToFile(StreamCandidate cand, Path dest, AudioChannel ch, long gen) {
        try {
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(cand.url()))
                    .header("User-Agent", cand.userAgent())
                    .header("Range", "bytes=0-");
            if (cand.origin() != null) {
                reqBuilder.header("Origin", cand.origin()).header("Referer", cand.origin() + "/");
            }
            HttpResponse<InputStream> resp = HTTP.send(
                    reqBuilder.timeout(Duration.ofSeconds(30)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = resp.body()) {
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    return false;
                }
                try (var out = Files.newOutputStream(dest)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (!running || ch.destroyed || gen != ch.playGeneration.get() || Thread.currentThread().isInterrupted()) {
                            return false;
                        }
                        out.write(buf, 0, n);
                    }
                }
            }
            return Files.size(dest) > 1024;
        } catch (Exception e) {
            return false;
        }
    }

    private static void updateChannelSpatialGain(AudioChannel ch, Minecraft mc) {
        if (!ch.isSpeaker || mc.player == null) {
            ch.spatialGain = 1.0f;
            return;
        }
        BlockPos pos = ch.speakerPos;
        double dist = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
        double norm = Math.clamp(1.0 - (dist / 28.0), 0.0, 1.0);
        ch.spatialGain = (float) (norm * norm);
    }

    public static void tickClient() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            currentDimensionId = mc.level.dimension().identifier().toString();
        }
        boolean anyUnmutedPlaying = false;

        var it = CHANNELS.entrySet().iterator();
        while (it.hasNext()) {
            AudioChannel ch = it.next().getValue();
            if (ch.isSpeaker) {
                if (mc.player == null || mc.level == null
                        || (!ch.dimensionId.isEmpty() && !ch.dimensionId.equals(currentDimensionId))) {
                    speakerViewSync.remove(ch.key);
                    ch.destroy();
                    it.remove();
                    continue;
                }
                double distSq = mc.player.distanceToSqr(ch.speakerPos.getX() + 0.5, ch.speakerPos.getY() + 0.5, ch.speakerPos.getZ() + 0.5);
                if (distSq > 50.0 * 50.0) {
                    speakerViewSync.remove(ch.key);
                    ch.destroy();
                    it.remove();
                    continue;
                }
                updateChannelSpatialGain(ch, mc);
            } else {
                ch.spatialGain = 1.0f;
            }

            if (ch.sync != null && ch.sync.hasTrack() && !ch.paused && ch.effectiveGain() > 0.001f) {
                anyUnmutedPlaying = true;
            }
        }

        float totalRawGain = 0f;
        for (AudioChannel ch : CHANNELS.values()) {
            if (ch.sync != null && ch.sync.hasTrack() && !ch.paused) {
                totalRawGain += ch.effectiveGain();
            }
        }
        mixHeadroomScale = (totalRawGain > 1.0f) ? (1.0f / totalRawGain) : 1.0f;
        for (AudioChannel ch : CHANNELS.values()) {
            ch.updateOpenAlGain();
        }

        clientTickCounter++;
        if (anyUnmutedPlaying) {
            mc.getMusicManager().stopPlaying();
            if (clientTickCounter % 20 == 0) {
                mc.getSoundManager().stop(null, SoundSource.MUSIC);
            }
        }
    }
}
