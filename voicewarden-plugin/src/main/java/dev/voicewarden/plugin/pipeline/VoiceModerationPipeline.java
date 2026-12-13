package dev.voicewarden.plugin.pipeline;

import dev.voicewarden.api.ConfirmationState;
import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.api.VoiceMuteRecord;
import dev.voicewarden.api.event.VoiceFlagEvent;
import dev.voicewarden.api.event.VoiceStrikeEvent;
import dev.voicewarden.core.audio.AbusePolicy;
import dev.voicewarden.core.audio.AcousticAbuseEvent;
import dev.voicewarden.core.audio.AudioEventSink;
import dev.voicewarden.core.audio.AudioTagMonitor;
import dev.voicewarden.core.audio.AudioTagSlice;
import dev.voicewarden.core.audio.FinalUtterance;
import dev.voicewarden.core.audio.LiveAudioChunk;
import dev.voicewarden.core.audio.MicSpamConfig;
import dev.voicewarden.core.audio.MusicSpamConfig;
import dev.voicewarden.core.audio.ShardedAudioPipeline;
import dev.voicewarden.core.audio.SoundboardSpamConfig;
import dev.voicewarden.core.config.MessageKey;
import dev.voicewarden.core.config.VoiceWardenConfig;
import dev.voicewarden.core.discord.DiscordWebhookClient;
import dev.voicewarden.core.discord.FlagWebhookPayload;
import dev.voicewarden.core.discord.MicSpamWebhookPayload;
import dev.voicewarden.core.discord.MuteWebhookPayload;
import dev.voicewarden.core.ipc.EngineClient;
import dev.voicewarden.core.ipc.EngineResultListener;
import dev.voicewarden.core.ipc.EngineSupervisorListener;
import dev.voicewarden.core.ipc.IpcMessage;
import dev.voicewarden.core.moderation.ConversationLine;
import dev.voicewarden.core.moderation.CustomCommandPlanner;
import dev.voicewarden.core.moderation.Detection;
import dev.voicewarden.core.moderation.DetectionPhase;
import dev.voicewarden.core.moderation.DurationParser;
import dev.voicewarden.core.moderation.EscalationStep;
import dev.voicewarden.core.moderation.MatchedWord;
import dev.voicewarden.core.moderation.ModerationDecision;
import dev.voicewarden.core.moderation.ModerationEngine;
import dev.voicewarden.core.moderation.MuteLadderSettings;
import dev.voicewarden.core.moderation.TranscriptAlignment;
import dev.voicewarden.core.moderation.ViolationCategory;
import dev.voicewarden.core.moderation.TranscriptBuffer;
import dev.voicewarden.core.moderation.TranscriptEntry;
import dev.voicewarden.core.wordlist.WordMatch;
import dev.voicewarden.core.wordlist.WordlistMatchResult;
import dev.voicewarden.core.wordlist.WordlistRegistry;
import dev.voicewarden.plugin.mute.NativeMuteService;
import dev.voicewarden.plugin.mute.PlayerDirectory;
import dev.voicewarden.plugin.mute.StrikeCountCache;
import dev.voicewarden.plugin.scheduler.TaskHandle;
import dev.voicewarden.plugin.scheduler.TaskScheduler;
import dev.voicewarden.plugin.text.MessageRenderer;
import dev.voicewarden.plugin.voice.SpeakerContextTracker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;

public final class VoiceModerationPipeline implements AudioEventSink, EngineResultListener, EngineSupervisorListener, AutoCloseable {

    public static final String ALERTS_PERMISSION = "voicewarden.alerts";
    public static final String AUTO_MODERATOR = "VoiceWarden";
    public static final String AUTO_MUTE_REASON = "Inappropriate voice chat";
    public static final String MIC_SPAM_MUTE_REASON = "Mic spam / excessive volume";
    public static final String SOUNDBOARD_MUTE_REASON = "Soundboard spam";
    public static final String MUSIC_MUTE_REASON = "Music spam";
    public static final String SOUND_EFFECT_MUTE_REASON = "Sound effect spam";
    public static final Duration LIVE_AUDIO_TTL = Duration.ofSeconds(90);
    public static final int MAX_LIVE_BUFFERS = 256;
    public static final Duration FINAL_AUDIO_TTL = Duration.ofMinutes(2);
    public static final int MAX_FINAL_AUDIO = 64;
    public static final Duration HANDLED_TTL = Duration.ofMinutes(10);
    public static final int MAX_HANDLED = 4096;
    public static final Duration VERIFY_TIMEOUT = Duration.ofSeconds(30);
    public static final int MAX_PENDING_VERIFICATIONS = 1024;
    public static final Duration SWEEP_PERIOD = Duration.ofSeconds(1);
    public static final Duration ACOUSTIC_DEDUP_WINDOW = Duration.ofSeconds(5);

    static final String DEBUG_TEMPLATE =
            "<dim><b>DEBUG</b></dim> <muted><kind></muted> <dim>·</dim> <accent><player></accent><dim>:</dim> <body><text></body> <warning><words></warning>";
    static final String DEBUG_VERIFY_CONFIRMED_TEMPLATE =
            "<dim><b>DEBUG</b></dim> <success><kind></success> <dim>·</dim> <accent><player></accent><dim>:</dim> <body><text></body>";
    static final String DEBUG_VERIFY_UNCONFIRMED_TEMPLATE =
            "<dim><b>DEBUG</b></dim> <warning><kind></warning> <dim>·</dim> <accent><player></accent><dim>:</dim> <muted><text></muted>";

    public record Settings(
            boolean doubleCheck,
            String appealUrl,
            int maxUtteranceSamples,
            String serverId,
            MicSpamConfig micSpam,
            SoundboardSpamConfig soundboardSpam,
            MusicSpamConfig musicSpam,
            boolean discordNotifyReportOnly,
            boolean liveDetection,
            FlagSeverity doubleCheckMinSeverity) {

        public Settings {
            Objects.requireNonNull(appealUrl, "appealUrl");
            Objects.requireNonNull(serverId, "serverId");
            Objects.requireNonNull(micSpam, "micSpam");
            Objects.requireNonNull(soundboardSpam, "soundboardSpam");
            Objects.requireNonNull(musicSpam, "musicSpam");
            maxUtteranceSamples = Math.max(1, maxUtteranceSamples);
            doubleCheckMinSeverity = doubleCheckMinSeverity == null ? FlagSeverity.MILD : doubleCheckMinSeverity;
        }

        public Settings(
                boolean doubleCheck,
                String appealUrl,
                int maxUtteranceSamples,
                String serverId,
                MicSpamConfig micSpam,
                SoundboardSpamConfig soundboardSpam,
                MusicSpamConfig musicSpam,
                boolean discordNotifyReportOnly) {
            this(doubleCheck, appealUrl, maxUtteranceSamples, serverId, micSpam, soundboardSpam, musicSpam,
                    discordNotifyReportOnly, true, FlagSeverity.MILD);
        }

        public Settings(boolean doubleCheck, String appealUrl, int maxUtteranceSamples, String serverId, MicSpamConfig micSpam) {
            this(doubleCheck, appealUrl, maxUtteranceSamples, serverId, micSpam,
                    SoundboardSpamConfig.defaults(), MusicSpamConfig.defaults(), false, true, FlagSeverity.MILD);
        }

        public static Settings from(VoiceWardenConfig config) {
            return new Settings(
                    config.engine().doubleCheckActive(),
                    config.moderation().appealUrl(),
                    config.audio().maxUtteranceSamples16k(),
                    config.serverId(),
                    config.audio().micSpam(),
                    config.audio().soundboardSpam(),
                    config.audio().musicSpam(),
                    config.discord().notifyReportOnly(),
                    config.audio().liveDetection() && config.engine().profile().supportsStreaming(),
                    config.engine().effectiveDoubleCheckMinSeverity());
        }
    }

    private enum AbuseCategory {
        MIC_SPAM(MessageKey.ALERTS_MIC_SPAM, MessageKey.MIC_SPAM_WARNING, MIC_SPAM_MUTE_REASON),
        SOUNDBOARD(MessageKey.ALERTS_SOUNDBOARD_SPAM, MessageKey.SOUNDBOARD_WARNING, SOUNDBOARD_MUTE_REASON),
        MUSIC(MessageKey.ALERTS_MUSIC_SPAM, MessageKey.MUSIC_WARNING, MUSIC_MUTE_REASON),
        SOUND_EFFECT(MessageKey.ALERTS_SOUND_EFFECT_SPAM, MessageKey.SOUND_EFFECT_WARNING, SOUND_EFFECT_MUTE_REASON);

        final MessageKey alertKey;
        final MessageKey warningKey;
        final String muteReason;

        AbuseCategory(MessageKey alertKey, MessageKey warningKey, String muteReason) {
            this.alertKey = alertKey;
            this.warningKey = warningKey;
            this.muteReason = muteReason;
        }

        AbusePolicy.Owner config(Settings s) {
            return switch (this) {
                case MIC_SPAM -> s.micSpam();
                case SOUNDBOARD -> s.soundboardSpam();
                case MUSIC -> s.musicSpam();
                case SOUND_EFFECT -> s.musicSpam().soundEffects();
            };
        }

        static AbuseCategory of(AcousticAbuseEvent.Kind kind) {
            return switch (kind) {
                case CLIPPING, LOUDNESS, BURST_SPAM -> MIC_SPAM;
                case SOUNDBOARD_REPEAT -> SOUNDBOARD;
                case MUSIC -> MUSIC;
                case SOUND_EFFECT -> SOUND_EFFECT;
            };
        }
    }

    public record AudioGuardStatus(
            boolean micSpam,
            boolean soundboard,
            boolean music,
            boolean soundEffects,
            String taggingModel,
            int soundEffectTagCount,
            long tagsProcessed) {

        public static final AudioGuardStatus NONE = new AudioGuardStatus(false, false, false, false, "", 0, 0);

        public AudioGuardStatus {
            Objects.requireNonNull(taggingModel, "taggingModel");
        }

        public boolean taggingRequired() {
            return music || (soundEffects && soundEffectTagCount > 0);
        }

        public String summary(boolean engineConnected) {
            return summary(engineConnected, false);
        }

        public String summary(boolean engineConnected, boolean engineLoading) {
            List<String> enabled = new ArrayList<>(4);
            if (micSpam) enabled.add("mic spam");
            if (soundboard) enabled.add("soundboard");
            if (music) enabled.add("music");
            if (soundEffects && soundEffectTagCount > 0) enabled.add("sound effects (" + soundEffectTagCount + " tags)");
            if (enabled.isEmpty()) {
                return "off";
            }
            String joined = String.join(", ", enabled);
            if (!taggingRequired()) {
                return joined;
            }
            if (!engineConnected) {
                String state = engineLoading ? "engine loading models" : "engine disconnected";
                return joined + " (" + state + "; " + taggingModel + " inactive)";
            }
            return joined + " via " + taggingModel + (tagsProcessed > 0 ? ", " + tagsProcessed + " slices tagged" : "");
        }
    }

    public record Status(
            boolean engineConnected,
            boolean engineLoading,
            String engineProfile,
            String engineVersion,
            double engineLatencyMs,
            boolean doubleCheck,
            int liveBuffers,
            int cachedUtterances,
            int pendingVerifications,
            long transcripts,
            long flags,
            long actions,
            long unconfirmed,
            int debugTargets,
            AudioGuardStatus audioGuard) {

        public Status {
            audioGuard = audioGuard == null ? AudioGuardStatus.NONE : audioGuard;
        }

        public Status(
                boolean engineConnected,
                String engineProfile,
                String engineVersion,
                double engineLatencyMs,
                boolean doubleCheck,
                int liveBuffers,
                int cachedUtterances,
                int pendingVerifications,
                long transcripts,
                long flags,
                long actions,
                long unconfirmed,
                int debugTargets,
                AudioGuardStatus audioGuard) {
            this(engineConnected, false, engineProfile, engineVersion, engineLatencyMs, doubleCheck,
                    liveBuffers, cachedUtterances, pendingVerifications, transcripts, flags, actions,
                    unconfirmed, debugTargets, audioGuard);
        }
    }

    public record Services(ModerationEngine moderation, DiscordWebhookClient discord) {

        public Services {
            Objects.requireNonNull(moderation, "moderation");
            Objects.requireNonNull(discord, "discord");
        }
    }

    record UtteranceKey(UUID playerId, long utteranceId) {
    }

    private record Hit(
            UtteranceKey key,
            String playerName,
            String transcript,
            @Nullable String verifiedTranscript,
            DetectionPhase phase,
            List<MatchedWord> matches,
            Map<String, String> matchTexts,
            Map<String, String> matchSources,
            short[] pcm,
            Instant detectedAt) {

        List<String> words() {
            return matches.stream().map(MatchedWord::word).distinct().toList();
        }

        FlagSeverity highestSeverity() {
            FlagSeverity best = FlagSeverity.MILD;
            for (MatchedWord match : matches) {
                best = FlagSeverity.highest(best, match.severity());
            }
            return best;
        }

        Hit withMatches(List<MatchedWord> updated) {
            return new Hit(key, playerName, transcript, verifiedTranscript, phase, List.copyOf(updated),
                    matchTexts, matchSources, pcm, detectedAt);
        }

        Hit withVerification(List<MatchedWord> updated, String verifierText) {
            return new Hit(key, playerName, transcript, verifierText, phase, List.copyOf(updated),
                    matchTexts, matchSources, pcm, detectedAt);
        }

        Hit withPcm(short[] audio) {
            return new Hit(key, playerName, transcript, verifiedTranscript, phase, matches,
                    matchTexts, matchSources, audio, detectedAt);
        }
    }

    private static final class Pending {
        private final Hit hit;
        private Hit parked;
        private Hit finalBackup;

        Pending(Hit hit) {
            this.hit = hit;
        }
    }

    private static final class PcmBuffer {
        private short[] samples = new short[0];
        private int length;

        synchronized void append(short[] chunk, int maxSamples) {
            int room = maxSamples - length;
            int count = Math.min(room, chunk.length);
            if (count <= 0) {
                return;
            }
            if (length + count > samples.length) {
                samples = Arrays.copyOf(samples, Math.min(maxSamples, Math.max(length + count, samples.length * 2)));
            }
            System.arraycopy(chunk, 0, samples, length, count);
            length += count;
        }

        synchronized short[] snapshot() {
            return Arrays.copyOf(samples, length);
        }
    }

    private final TaskScheduler scheduler;
    private final PlayerDirectory players;
    private final MessageRenderer messages;
    private final WordlistRegistry wordlist;
    private final TranscriptBuffer transcripts;
    private final SpeakerContextTracker speakers;
    private final StrikeCountCache strikeCounts;
    private final NativeMuteService mutes;
    private final Consumer<Event> callEvent;
    private final BooleanSupplier primaryThread;
    private final Consumer<String> consoleCommand;
    private final Clock clock;
    private final Logger logger;
    private final ExpiringCache<UtteranceKey, PcmBuffer> liveAudio;
    private final ExpiringCache<UtteranceKey, short[]> finalAudio;
    private final ExpiringCache<UtteranceKey, short[]> tagAudio;
    private final ExpiringCache<UtteranceKey, Set<String>> handled;
    private final ExpiringCache<UtteranceKey, Set<String>> retryOnFinal;
    private final ExpiringCache<UtteranceKey, Pending> pending;
    private final ExpiringCache<UtteranceKey, Integer> staleVerifications;
    private final Map<UUID, Set<CommandSender>> debugViewers = new ConcurrentHashMap<>();
    private final Map<AbuseCategory, Map<UUID, Instant>> abuseCooldowns = new EnumMap<>(AbuseCategory.class);
    private final Map<UUID, Deque<Instant>> audioSpamHits = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> lastAudioAction = new ConcurrentHashMap<>();
    private final AudioTagMonitor tagMonitor;
    private final AtomicLong transcriptCount = new AtomicLong();
    private final AtomicLong flagCount = new AtomicLong();
    private final AtomicLong actionCount = new AtomicLong();
    private final AtomicLong unconfirmedCount = new AtomicLong();
    private final AtomicLong tagCount = new AtomicLong();
    private final List<TaskHandle> tasks = new ArrayList<>();
    private volatile Settings settings;
    private volatile Services services;
    private volatile @Nullable EngineClient client;
    private volatile @Nullable EngineClient loadingClient;
    private volatile @Nullable ShardedAudioPipeline audio;
    private volatile boolean closed;

    public VoiceModerationPipeline(
            Settings settings,
            Services services,
            TaskScheduler scheduler,
            PlayerDirectory players,
            MessageRenderer messages,
            WordlistRegistry wordlist,
            TranscriptBuffer transcripts,
            SpeakerContextTracker speakers,
            StrikeCountCache strikeCounts,
            NativeMuteService mutes,
            Consumer<Event> callEvent,
            BooleanSupplier primaryThread,
            Consumer<String> consoleCommand,
            Clock clock,
            Logger logger) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.services = Objects.requireNonNull(services, "services");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.players = Objects.requireNonNull(players, "players");
        this.messages = Objects.requireNonNull(messages, "messages");
        this.wordlist = Objects.requireNonNull(wordlist, "wordlist");
        this.transcripts = Objects.requireNonNull(transcripts, "transcripts");
        this.speakers = Objects.requireNonNull(speakers, "speakers");
        this.strikeCounts = Objects.requireNonNull(strikeCounts, "strikeCounts");
        this.mutes = Objects.requireNonNull(mutes, "mutes");
        this.callEvent = Objects.requireNonNull(callEvent, "callEvent");
        this.primaryThread = Objects.requireNonNull(primaryThread, "primaryThread");
        this.consoleCommand = Objects.requireNonNull(consoleCommand, "consoleCommand");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.liveAudio = new ExpiringCache<>(LIVE_AUDIO_TTL, MAX_LIVE_BUFFERS, clock);
        this.finalAudio = new ExpiringCache<>(FINAL_AUDIO_TTL, MAX_FINAL_AUDIO, clock);
        this.tagAudio = new ExpiringCache<>(FINAL_AUDIO_TTL, MAX_FINAL_AUDIO, clock);
        this.handled = new ExpiringCache<>(HANDLED_TTL, MAX_HANDLED, clock);
        this.retryOnFinal = new ExpiringCache<>(HANDLED_TTL, MAX_HANDLED, clock);
        this.pending = new ExpiringCache<>(VERIFY_TIMEOUT, MAX_PENDING_VERIFICATIONS, clock);
        this.staleVerifications = new ExpiringCache<>(HANDLED_TTL, MAX_PENDING_VERIFICATIONS, clock);
        this.tagMonitor = new AudioTagMonitor(settings.musicSpam());
        for (AbuseCategory category : AbuseCategory.values()) {
            abuseCooldowns.put(category, new ConcurrentHashMap<>());
        }
    }

    public void bindAudio(ShardedAudioPipeline pipeline) {
        this.audio = Objects.requireNonNull(pipeline, "pipeline");
    }

    public void start() {
        synchronized (tasks) {
            tasks.add(scheduler.runAsyncFixedRate(this::sweep, SWEEP_PERIOD, SWEEP_PERIOD));
        }
    }

    public void update(Settings newSettings, Services newServices) {
        this.settings = Objects.requireNonNull(newSettings, "newSettings");
        this.services = Objects.requireNonNull(newServices, "newServices");
        this.tagMonitor.updateConfig(newSettings.musicSpam());
    }

    public Services services() {
        return services;
    }

    public Optional<EngineClient> client() {
        EngineClient current = client;
        return current != null && current.isConnected() ? Optional.of(current) : Optional.empty();
    }

    @Override
    public void onEngineLoading(EngineClient engineClient, long pid) {
        if (closed) {
            return;
        }
        this.client = null;
        this.loadingClient = engineClient;
        logger.info("Speech engine connected (pid " + pid + ", profile " + engineClient.engineProfile()
                + ", version " + engineClient.engineVersion() + "); loading speech models.");
    }

    @Override
    public void onEngineReady(EngineClient engineClient, long pid) {
        if (closed) {
            return;
        }
        this.loadingClient = null;
        this.client = engineClient;
        logger.info("Speech engine is ready (pid " + pid + ", profile " + engineClient.engineProfile()
                + ", version " + engineClient.engineVersion() + ").");
    }

    @Override
    public void onEngineLost(long pid, String reason) {
        if (closed) {
            return;
        }
        this.loadingClient = null;
        this.client = null;
        logger.warning("Speech engine stopped (pid " + pid + "): " + reason + ". Voice is not transcribed until it restarts.");
        flushPending();
    }

    @Override
    public void onRestartScheduled(int restartsInWindow, Duration delay) {
        if (closed) {
            return;
        }
        logger.info("Restarting the speech engine in " + DurationParser.format(delay) + " (restart " + restartsInWindow + " in the window).");
    }

    @Override
    public void onGaveUp(String reason) {
        if (closed) {
            return;
        }
        this.loadingClient = null;
        this.client = null;
        logger.severe("The speech engine kept failing and will not be restarted: " + reason + ". Run /vw reload after fixing it.");
        flushPending();
    }

    @Override
    public void onDisconnected(Throwable cause) {
        if (closed) {
            return;
        }
        flushPending();
    }

    @Override
    public void onLiveChunk(LiveAudioChunk chunk) {
        if (closed || !settings.liveDetection()) {
            return;
        }
        UtteranceKey key = new UtteranceKey(chunk.playerId(), chunk.utteranceId());
        int max = settings.maxUtteranceSamples();
        liveAudio.update(key, ignored -> new PcmBuffer(), buffer -> {
            buffer.append(chunk.pcm16k(), max);
            return buffer;
        });
        client().ifPresent(engine -> engine.sendLiveChunk(chunk));
    }

    @Override
    public void onFinalUtterance(FinalUtterance utterance) {
        if (closed) {
            return;
        }
        UtteranceKey key = new UtteranceKey(utterance.playerId(), utterance.utteranceId());
        finalAudio.put(key, utterance.pcm16k());
        liveAudio.remove(key);
        client().ifPresent(engine -> engine.sendFinalUtterance(utterance, false));
    }

    @Override
    public void onAcousticAbuse(AcousticAbuseEvent event) {
        dispatchAcousticAbuse(event, true);
    }

    @Override
    public void onAudioTagSlice(AudioTagSlice slice) {
        if (closed || !settings.musicSpam().taggingRequired()) {
            return;
        }
        UtteranceKey key = new UtteranceKey(slice.playerId(), slice.utteranceId());
        tagAudio.put(key, slice.pcm16k());
        client().ifPresent(engine -> engine.sendAudioTagRequest(
                slice.playerId(), slice.utteranceId(), slice.durationMs(), slice.pcm16k()));
    }

    @Override
    public void onAudioTag(IpcMessage.AudioTagResult result) {
        if (closed) {
            return;
        }
        tagCount.incrementAndGet();
        notifyTagDebug(result);
        UtteranceKey key = new UtteranceKey(result.playerId(), result.utteranceId());
        short[] audio = tagAudio.get(key);
        if (audio == null) {
            audio = audioFor(key);
        }
        List<AcousticAbuseEvent> triggered = tagMonitor.record(result, audio, clock.instant());
        for (AcousticAbuseEvent event : triggered) {
            dispatchAcousticAbuse(event, false);
        }
    }

    @Override
    public void onTranscript(IpcMessage.TranscriptResult result) {
        if (closed) {
            return;
        }
        UtteranceKey key = new UtteranceKey(result.playerId(), result.utteranceId());
        if (result.isVerificationResult()) {
            scheduler.runAsync(() -> resolveVerification(key, result));
            return;
        }
        boolean blank = result.text().isBlank();
        WordlistMatchResult match = blank ? WordlistMatchResult.EMPTY : wordlist.match(result.text());
        notifyDebug(result, match);
        Instant now = clock.instant();
        if (result.isFinal() && !blank) {
            transcriptCount.incrementAndGet();
            transcripts.append(result.playerId(), match.hasMatches()
                    ? TranscriptEntry.flagged(now, result.text(), match.highestSeverity())
                    : TranscriptEntry.clean(now, result.text()));
        }
        DetectionPhase phase = result.isFinal() ? DetectionPhase.FINAL : DetectionPhase.LIVE;
        if (!match.hasMatches()) {
            if (result.isFinal()) {
                finalAudio.remove(key);
            }
            return;
        }
        short[] snapshot = audioFor(key);
        List<MatchedWord> allMatches = toMatches(match);
        Map<String, String> matchTexts = toMatchTexts(result.text(), match);
        Map<String, String> matchSources = toMatchSources(match);
        Set<String> claimed = claim(key, match.matchedWords(), phase);
        if (claimed.isEmpty()) {
            if (phase == DetectionPhase.FINAL) {
                Hit backup = new Hit(key, nameOf(result.playerId()), result.text(), null, phase,
                        allMatches, matchTexts, matchSources, snapshot, now);
                attachFinalBackup(backup);
            }
            return;
        }
        List<MatchedWord> toProcess = phase == DetectionPhase.FINAL && claimed.size() < allMatches.size()
                ? allMatches.stream().filter(word -> claimed.contains(word.word())).toList()
                : allMatches;
        Hit hit = new Hit(key, nameOf(result.playerId()), result.text(), null, phase,
                toProcess.isEmpty() ? allMatches : toProcess, matchTexts, matchSources, snapshot, now);
        scheduler.runAsync(() -> handleHit(hit));
    }

    public boolean toggleDebug(CommandSender viewer, UUID targetId) {
        Set<CommandSender> viewers = debugViewers.computeIfAbsent(targetId, id -> new CopyOnWriteArraySet<>());
        if (viewers.remove(viewer)) {
            debugViewers.computeIfPresent(targetId, (id, set) -> set.isEmpty() ? null : set);
            return false;
        }
        viewers.add(viewer);
        return true;
    }

    public boolean isDebugging(CommandSender viewer, UUID targetId) {
        Set<CommandSender> viewers = debugViewers.get(targetId);
        return viewers != null && viewers.contains(viewer);
    }

    public void removeViewer(UUID viewerId) {
        for (Map.Entry<UUID, Set<CommandSender>> entry : debugViewers.entrySet()) {
            entry.getValue().removeIf(viewer -> viewer instanceof Player player && player.getUniqueId().equals(viewerId));
        }
        debugViewers.values().removeIf(Set::isEmpty);
    }

    public void pardon(UUID playerId) {
        audioSpamHits.remove(playerId);
        lastAudioAction.remove(playerId);
        abuseCooldowns.values().forEach(map -> map.remove(playerId));
        tagMonitor.clearPlayer(playerId);
    }

    public void onPlayerQuit(UUID playerId) {
        services.moderation().clearSession(playerId);
        tagMonitor.clearPlayer(playerId);
        liveAudio.removeKeys(key -> key.playerId().equals(playerId) && !pending.containsKey(key));
        finalAudio.removeKeys(key -> key.playerId().equals(playerId) && !pending.containsKey(key));
        tagAudio.removeKeys(key -> key.playerId().equals(playerId));
        removeViewer(playerId);
        debugViewers.remove(playerId);
    }

    public void sweep() {
        if (closed) {
            return;
        }
        Instant now = clock.instant();
        liveAudio.removeExpired();
        finalAudio.removeExpired();
        tagAudio.removeExpired();
        handled.removeExpired();
        retryOnFinal.removeExpired();
        tagMonitor.sweep(now);
        Settings current = settings;
        Duration maxWindow = Duration.ZERO;
        for (AbuseCategory category : AbuseCategory.values()) {
            AbusePolicy.Owner cfg = category.config(current);
            Instant cooledDown = now.minus(cfg.cooldown());
            abuseCooldowns.get(category).values().removeIf(last -> !last.isAfter(cooledDown));
            if (cfg.escalationWindow().compareTo(maxWindow) > 0) {
                maxWindow = cfg.escalationWindow();
            }
        }
        Instant hitCutoff = now.minus(maxWindow);
        audioSpamHits.forEach((id, ignored) -> audioSpamHits.computeIfPresent(id, (key, history) -> {
            while (!history.isEmpty() && !history.peekFirst().isAfter(hitCutoff)) {
                history.pollFirst();
            }
            return history.isEmpty() ? null : history;
        }));
        Instant dedupCutoff = now.minus(ACOUSTIC_DEDUP_WINDOW);
        lastAudioAction.values().removeIf(last -> !last.isAfter(dedupCutoff));
        List<Map.Entry<UtteranceKey, Pending>> expiredEntries;
        synchronized (pending) {
            staleVerifications.removeExpired();
            expiredEntries = pending.removeExpired();
            for (Map.Entry<UtteranceKey, Pending> expired : expiredEntries) {
                staleVerifications.update(expired.getKey(), ignored -> 0, count -> count + 1);
            }
        }
        for (Map.Entry<UtteranceKey, Pending> expired : expiredEntries) {
            logger.fine("Double Check timed out for " + expired.getValue().hit.playerName() + "; reporting the hit as unconfirmed.");
            settleUnanswered(expired.getValue());
        }
    }

    public Status status() {
        EngineClient current = client;
        boolean connected = current != null && current.isConnected();
        EngineClient loading = loadingClient;
        boolean engineLoading = !connected && loading != null && loading.isConnected();
        EngineClient metadata = connected ? current : (engineLoading ? loading : null);
        Settings currentSettings = settings;
        MusicSpamConfig music = currentSettings.musicSpam();
        AudioGuardStatus guard = new AudioGuardStatus(
                currentSettings.micSpam().enabled(),
                currentSettings.soundboardSpam().enabled(),
                music.enabled(),
                music.soundEffects().enabled(),
                "CED-" + music.model().name(),
                music.soundEffects().tags().size(),
                tagCount.get());
        return new Status(
                connected,
                engineLoading,
                metadata != null ? metadata.engineProfile() : "",
                metadata != null ? metadata.engineVersion() : "",
                connected ? current.averageLatencyMs() : -1,
                currentSettings.doubleCheck(),
                liveAudio.size(),
                finalAudio.size(),
                pending.size(),
                transcriptCount.get(),
                flagCount.get(),
                actionCount.get(),
                unconfirmedCount.get(),
                debugViewers.size(),
                guard);
    }

    @Override
    public void close() {
        closed = true;
        synchronized (tasks) {
            tasks.forEach(TaskHandle::cancel);
            tasks.clear();
        }
        loadingClient = null;
        client = null;
        liveAudio.drain();
        finalAudio.drain();
        tagAudio.drain();
        handled.drain();
        retryOnFinal.drain();
        synchronized (pending) {
            pending.drain();
            staleVerifications.drain();
        }
        debugViewers.clear();
        tagMonitor.clearAll();
        abuseCooldowns.values().forEach(Map::clear);
        audioSpamHits.clear();
        lastAudioAction.clear();
    }

    private void dispatchAcousticAbuse(AcousticAbuseEvent event, boolean checkCooldown) {
        if (closed) {
            return;
        }
        Settings current = settings;
        AbuseCategory category = AbuseCategory.of(event.kind());
        AbusePolicy.Owner cfg = category.config(current);
        if (!cfg.enabled() || mutes.isMuted(event.playerId())) {
            return;
        }
        Duration cooldown = category == AbuseCategory.MIC_SPAM
                ? cfg.cooldown().minusMillis(current.micSpam().minDurationMs()) : cfg.cooldown();
        if (checkCooldown && !claimCooldown(abuseCooldowns.get(category), event.playerId(), cooldown)) {
            return;
        }
        if (!claimCooldown(lastAudioAction, event.playerId(), ACOUSTIC_DEDUP_WINDOW)) {
            return;
        }
        notifyAcousticDebug(event);
        scheduler.runAsync(() -> handleAcousticAbuse(event, category, current));
    }

    private boolean claimCooldown(Map<UUID, Instant> map, UUID playerId, Duration window) {
        Instant now = clock.instant();
        AtomicBoolean fresh = new AtomicBoolean();
        map.compute(playerId, (id, last) -> {
            if (last != null && now.isBefore(last.plus(window))) {
                return last;
            }
            fresh.set(true);
            return now;
        });
        return fresh.get();
    }

    private int recordAbuseHit(AbuseCategory category, UUID playerId, Settings current) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(category.config(current).escalationWindow());
        int[] count = new int[1];
        audioSpamHits.compute(playerId, (id, history) -> {
            Deque<Instant> hits = history != null ? history : new ArrayDeque<>();
            while (!hits.isEmpty() && !hits.peekFirst().isAfter(cutoff)) {
                hits.pollFirst();
            }
            hits.addLast(now);
            count[0] = hits.size();
            return hits;
        });
        return count[0];
    }

    private void handleAcousticAbuse(AcousticAbuseEvent event, AbuseCategory category, Settings currentSettings) {
        if (closed || mutes.isMuted(event.playerId())) {
            return;
        }
        Services current = services;
        AbusePolicy.Owner cfg = category.config(currentSettings);
        UUID playerId = event.playerId();
        String playerName = nameOf(playerId);
        int hitNumber = recordAbuseHit(category, playerId, currentSettings);
        EscalationStep step = cfg.stepForHit(hitNumber);
        VoiceAction action = step.action();
        ViolationCategory violationCategory = ViolationCategory.of(event.kind());
        flagCount.incrementAndGet();
        actionCount.incrementAndGet();
        Map<String, String> values = alertValuesFor(event, category, playerName, action);
        alertStaff(category.alertKey, values);
        logger.info(messages.plain(category.alertKey, values).replaceAll("\\s+", " ").trim());
        switch (action) {
            case REPORT -> {
            }
            case WARN -> tellPlayer(playerId, category.warningKey, Map.of("player", playerName));
            case COMMAND -> runConsoleCommand(CustomCommandPlanner.interpolate(
                    step.commandTemplate().orElseThrow(), playerName, "", "",
                    category.muteReason, violationCategory.configKey()));
            case MUTE -> {
                if (hitNumber >= cfg.escalationSteps().size()) {
                    audioSpamHits.remove(playerId);
                }
                lastAudioAction.remove(playerId);
                Duration duration = resolveAudioMuteDuration(step, violationCategory, playerId, current);
                autoMute(playerId, playerName, duration, category.muteReason, violationCategory.configKey(),
                        "", event.pcm16k(), current, List.of());
            }
        }
        if (cfg.notifyDiscord()) {
            send(current.discord().sendMicSpam(MicSpamWebhookPayload.of(event, playerName, action, clock.instant())),
                    event.kind().label());
        }
    }

    private @Nullable Duration resolveAudioMuteDuration(
            EscalationStep step, ViolationCategory category, UUID playerId, Services current) {
        if (step.customDuration()) {
            return step.duration();
        }
        MuteLadderSettings ladder = current.moderation().ladder();
        Instant now = clock.instant();
        String scopeCategory = ladder.scope() == MuteLadderSettings.Scope.CATEGORY ? category.configKey() : null;
        int priorMutes = current.moderation().strikes()
                .mutesSince(playerId, ladder.ladderWindowStart(category, now), scopeCategory);
        return ladder.resolveDuration(category, priorMutes).orElse(null);
    }

    private Map<String, String> alertValuesFor(
            AcousticAbuseEvent event, AbuseCategory category, String playerName, VoiceAction action) {
        Map<String, String> values = new HashMap<>();
        values.put("player", playerName);
        values.put("action", action.name().toLowerCase(Locale.ROOT));
        values.put("server", settings.serverId());
        String duration = String.format(Locale.ROOT, "%.1fs", event.durationMs() / 1000.0);
        switch (category) {
            case MIC_SPAM -> {
                values.put("kind", event.kind().label());
                values.put("peak", percent(AcousticAbuseEvent.peakLevel(event.peakRms())));
                values.put("clipping", percent(event.clippingRatio()));
                values.put("duration", duration);
            }
            case SOUNDBOARD -> {
                values.put("count", Integer.toString(event.hitCount()));
                values.put("similarity", percent(event.score()));
                values.put("duration", duration);
            }
            case MUSIC -> {
                values.put("confidence", percent(event.score()));
                values.put("duration", duration);
            }
            case SOUND_EFFECT -> {
                values.put("tag", shortTagLabel(event.detail()));
                values.put("confidence", percent(event.score()));
                values.put("count", Integer.toString(event.hitCount()));
            }
        }
        return values;
    }

    private static String shortTagLabel(String raw) {
        if (raw == null || raw.isBlank()) {
            return "sound effect";
        }
        String trimmed = raw.strip();
        int comma = trimmed.indexOf(',');
        if (comma > 0) {
            trimmed = trimmed.substring(0, comma).strip();
        }
        int paren = trimmed.indexOf('(');
        if (paren > 0) {
            trimmed = trimmed.substring(0, paren).strip();
        }
        return trimmed.isEmpty() ? "sound effect" : trimmed;
    }

    private static String percent(double ratio) {
        return Math.round(Math.clamp(ratio, 0.0, 1.0) * 100) + "%";
    }

    private Set<String> claim(UtteranceKey key, List<String> words, DetectionPhase phase) {
        Set<String> fresh = new LinkedHashSet<>();
        handled.update(key, ignored -> new LinkedHashSet<>(), seen -> {
            Set<String> next = new LinkedHashSet<>(seen);
            for (String word : words) {
                if (next.add(word)) {
                    fresh.add(word);
                }
            }
            return next;
        });
        if (phase == DetectionPhase.FINAL) {
            Set<String> retry = retryOnFinal.remove(key);
            if (retry != null) {
                for (String word : words) {
                    if (retry.contains(word)) {
                        fresh.add(word);
                    }
                }
            }
        }
        return fresh;
    }

    private void attachFinalBackup(Hit backup) {
        Hit dispatchNow = null;
        synchronized (pending) {
            Pending inFlight = pending.get(backup.key());
            if (inFlight != null && inFlight.hit.phase() == DetectionPhase.LIVE) {
                inFlight.finalBackup = backup;
                return;
            }
            Set<String> retry = retryOnFinal.remove(backup.key());
            if (retry != null) {
                List<MatchedWord> remaining = backup.matches().stream()
                        .filter(match -> retry.contains(match.word()))
                        .toList();
                if (!remaining.isEmpty()) {
                    dispatchNow = backup.withMatches(remaining);
                }
            }
        }
        if (dispatchNow != null) {
            Hit ready = dispatchNow;
            scheduler.runAsync(() -> handleHit(ready));
        }
    }

    private void handleHit(Hit hit) {
        if (!settings.doubleCheck() || !hit.highestSeverity().isAtLeast(settings.doubleCheckMinSeverity())) {
            adjudicate(hit, ConfirmationState.UNCHECKED);
            return;
        }
        Optional<EngineClient> engine = client();
        if (engine.isEmpty()) {
            settleUnverifiable(hit);
            return;
        }
        requestVerification(engine.get(), hit);
    }

    private void requestVerification(EngineClient engine, Hit hit) {
        short[] pcm = hit.pcm().length > 0 ? hit.pcm() : audioFor(hit.key());
        Hit resolvedHit = pcm.length > 0 && hit.pcm().length == 0 ? hit.withPcm(pcm) : hit;
        synchronized (pending) {
            Pending inFlight = pending.get(resolvedHit.key());
            if (inFlight != null) {
                inFlight.parked = inFlight.parked == null ? resolvedHit : merge(inFlight.parked, resolvedHit);
                return;
            }
            if (pcm.length > 0) {
                pending.put(resolvedHit.key(), new Pending(resolvedHit));
            }
        }
        if (pcm.length == 0) {
            settleUnverifiable(resolvedHit);
            return;
        }
        if (!engine.sendVerifyRequest(resolvedHit.key().playerId(), resolvedHit.key().utteranceId(),
                String.join(" ", resolvedHit.words()), pcm)) {
            Pending removed;
            synchronized (pending) {
                removed = pending.remove(resolvedHit.key());
            }
            if (removed != null) {
                settleUnverifiable(resolvedHit);
                followUp(removed, Set.copyOf(resolvedHit.words()));
            }
        }
    }

    private void resolveVerification(UtteranceKey key, IpcMessage.TranscriptResult result) {
        Pending resolved;
        synchronized (pending) {
            Integer stale = staleVerifications.get(key);
            if (stale != null && stale > 0) {
                if (stale == 1) {
                    staleVerifications.remove(key);
                } else {
                    staleVerifications.put(key, stale - 1);
                }
                return;
            }
            resolved = pending.remove(key);
        }
        if (resolved == null) {
            return;
        }
        List<MatchedWord> corroborated = corroboratedMatches(resolved.hit, result.text());
        ConfirmationState effectiveState = corroborated.isEmpty()
                ? ConfirmationState.UNCONFIRMED
                : ConfirmationState.CONFIRMED;
        notifyVerifyDebug(result, effectiveState);
        Set<String> rejectedWords = unconfirmedWords(resolved.hit.matches(), corroborated);
        if (!corroborated.isEmpty()) {
            if (!rejectedWords.isEmpty() && resolved.hit.phase() == DetectionPhase.LIVE) {
                rememberRetryOnFinal(resolved.hit.key(), rejectedWords);
            }
            adjudicate(resolved.hit.withVerification(corroborated, result.text()), ConfirmationState.CONFIRMED);
        } else {
            settleUnverifiable(resolved.hit);
        }
        followUp(resolved, rejectedWords);
    }

    private static Set<String> unconfirmedWords(List<MatchedWord> primary, List<MatchedWord> corroborated) {
        Map<String, FlagSeverity> confirmedSeverity = new HashMap<>();
        for (MatchedWord match : corroborated) {
            confirmedSeverity.merge(match.word(), match.severity(), FlagSeverity::highest);
        }
        Set<String> rejected = new LinkedHashSet<>();
        for (MatchedWord match : primary) {
            FlagSeverity confirmed = confirmedSeverity.get(match.word());
            if (confirmed == null || !confirmed.isAtLeast(match.severity())) {
                rejected.add(match.word());
            }
        }
        return rejected;
    }

    private void rememberRetryOnFinal(UtteranceKey key, Collection<String> words) {
        retryOnFinal.update(key, ignored -> new LinkedHashSet<>(), existing -> {
            Set<String> next = new LinkedHashSet<>(existing);
            next.addAll(words);
            return next;
        });
    }

    private List<MatchedWord> corroboratedMatches(Hit hit, String verifierText) {
        if (verifierText == null || verifierText.isBlank()) {
            return List.of();
        }
        WordlistMatchResult verified = wordlist.match(verifierText);
        Map<String, FlagSeverity> verifiedSeverities = new LinkedHashMap<>();
        for (WordMatch match : verified.matches()) {
            verifiedSeverities.merge(match.word().toLowerCase(Locale.ROOT), match.severity(), FlagSeverity::highest);
        }
        List<MatchedWord> corroborated = new ArrayList<>();
        for (MatchedWord match : hit.matches()) {
            String primaryWord = match.word().toLowerCase(Locale.ROOT);
            FlagSeverity exactSeverity = verifiedSeverities.get(primaryWord);
            if (exactSeverity != null && exactSeverity.isAtLeast(match.severity())) {
                corroborated.add(match);
                continue;
            }
            FlagSeverity variantSeverity = bestVariantSeverity(primaryWord, verifiedSeverities);
            if (variantSeverity != null && variantSeverity.isAtLeast(match.severity())) {
                corroborated.add(match);
                continue;
            }
            String primaryText = hit.matchTexts().getOrDefault(match.word(), match.word());
            String source = hit.matchSources().getOrDefault(match.word(), "");
            Optional<TranscriptAlignment.AlignedSpan> span = TranscriptAlignment.findAlignedSpan(primaryText, verifierText)
                    .or(() -> primaryText.equals(match.word())
                            ? Optional.empty()
                            : TranscriptAlignment.findAlignedSpan(match.word(), verifierText));
            if (span.isPresent() && !wordlist.isSuppressed(verifierText, source, span.get().startIndex(), span.get().endIndex())) {
                corroborated.add(match);
                continue;
            }
            FlagSeverity downgraded = higherSeverity(exactSeverity, variantSeverity);
            if (downgraded != null) {
                corroborated.add(new MatchedWord(match.word(), downgraded));
            }
        }
        return corroborated;
    }

    private static @Nullable FlagSeverity bestVariantSeverity(
            String primaryWord, Map<String, FlagSeverity> verifiedSeverities) {
        String primaryStem = nonRhoticStem(primaryWord);
        if (primaryStem == null) {
            return null;
        }
        FlagSeverity best = null;
        for (Map.Entry<String, FlagSeverity> entry : verifiedSeverities.entrySet()) {
            if (primaryStem.equals(nonRhoticStem(entry.getKey()))) {
                best = higherSeverity(best, entry.getValue());
            }
        }
        return best;
    }

    private static @Nullable FlagSeverity higherSeverity(@Nullable FlagSeverity first, @Nullable FlagSeverity second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return FlagSeverity.highest(first, second);
    }

    private static @Nullable String nonRhoticStem(String word) {
        String base = word.endsWith("s") || word.endsWith("z") ? word.substring(0, word.length() - 1) : word;
        String stem;
        if (base.endsWith("er")) {
            stem = base.substring(0, base.length() - 2);
        } else if (base.endsWith("ah")) {
            stem = base.substring(0, base.length() - 2);
        } else if (base.endsWith("a")) {
            stem = base.substring(0, base.length() - 1);
        } else {
            return null;
        }
        return stem.length() >= 4 ? stem : null;
    }

    private void followUp(Pending resolved, Set<String> rejectedWords) {
        Hit next;
        synchronized (pending) {
            Hit parked = resolved.parked;
            Hit backup = null;
            if (!rejectedWords.isEmpty() && resolved.finalBackup != null) {
                List<MatchedWord> remaining = resolved.finalBackup.matches().stream()
                        .filter(match -> rejectedWords.contains(match.word()))
                        .toList();
                if (!remaining.isEmpty()) {
                    backup = resolved.finalBackup.withMatches(remaining);
                    retryOnFinal.remove(backup.key());
                }
            }
            if (backup != null) {
                next = parked == null ? backup : merge(backup, parked);
            } else {
                next = parked;
            }
        }
        if (next != null) {
            handleHit(next);
        }
    }

    private void flushPending() {
        List<Map.Entry<UtteranceKey, Pending>> unanswered;
        synchronized (pending) {
            unanswered = pending.drain();
            staleVerifications.drain();
        }
        for (Map.Entry<UtteranceKey, Pending> entry : unanswered) {
            scheduler.runAsync(() -> settleUnanswered(entry.getValue()));
        }
    }

    private void settleUnanswered(Pending unanswered) {
        settleUnverifiable(unanswered.hit);
        Hit parked = unanswered.parked;
        if (parked != null) {
            settleUnverifiable(parked);
        }
        Hit backup = unanswered.finalBackup;
        if (backup != null) {
            settleUnverifiable(backup);
        }
    }

    private void settleUnverifiable(Hit hit) {
        if (hit.phase() == DetectionPhase.LIVE) {
            rememberRetryOnFinal(hit.key(), hit.words());
        }
        adjudicate(hit, ConfirmationState.UNCONFIRMED);
    }

    private static Hit merge(Hit first, Hit second) {
        Map<String, MatchedWord> words = new LinkedHashMap<>();
        for (MatchedWord word : first.matches()) {
            words.put(word.word(), word);
        }
        for (MatchedWord word : second.matches()) {
            words.merge(word.word(), word, (a, b) -> a.severity().isAtLeast(b.severity()) ? a : b);
        }
        String transcript = second.transcript().length() >= first.transcript().length() ? second.transcript() : first.transcript();
        DetectionPhase phase = first.phase() == DetectionPhase.FINAL || second.phase() == DetectionPhase.FINAL
                ? DetectionPhase.FINAL : DetectionPhase.LIVE;
        short[] audio = second.pcm().length >= first.pcm().length ? second.pcm() : first.pcm();
        Instant detectedAt = first.detectedAt().isBefore(second.detectedAt()) ? first.detectedAt() : second.detectedAt();
        Map<String, String> matchTexts = new LinkedHashMap<>(first.matchTexts());
        matchTexts.putAll(second.matchTexts());
        Map<String, String> matchSources = new LinkedHashMap<>(first.matchSources());
        matchSources.putAll(second.matchSources());
        return new Hit(second.key(), second.playerName(), transcript, null, phase, List.copyOf(words.values()),
                Map.copyOf(matchTexts), Map.copyOf(matchSources), audio, detectedAt);
    }

    private void adjudicate(Hit hit, ConfirmationState state) {
        String keywordTranscript = hit.verifiedTranscript() != null ? hit.verifiedTranscript() : hit.transcript();
        Detection detection = new Detection(hit.key().playerId(), hit.playerName(), Long.toString(hit.key().utteranceId()),
                hit.phase(), hit.transcript(), keywordTranscript, hit.matches(), state);
        flagCount.incrementAndGet();
        Optional<Player> online = players.online(hit.key().playerId());
        if (online.isEmpty()) {
            if (fireFlagEvent(detection, true)) {
                act(hit, detection);
            }
            return;
        }
        AtomicBoolean fired = new AtomicBoolean();
        Runnable fireAsync = () -> {
            if (fired.compareAndSet(false, true) && fireFlagEvent(detection, true)) {
                act(hit, detection);
            }
        };
        TaskHandle handle = scheduler.runForEntity(online.get(), () -> {
            if (fired.compareAndSet(false, true) && fireFlagEvent(detection, !primaryThread.getAsBoolean())) {
                scheduler.runAsync(() -> act(hit, detection));
            }
        }, () -> scheduler.runAsync(fireAsync));
        if (handle == TaskHandle.NONE && !fired.get()) {
            fireAsync.run();
        }
    }

    private boolean fireFlagEvent(Detection detection, boolean async) {
        VoiceFlagEvent event = new VoiceFlagEvent(async, detection.playerId(), detection.playerName(), detection.transcript(),
                detection.matchedWords(), detection.highestSeverity().orElse(FlagSeverity.MILD), detection.confirmation(),
                detection.phase() == DetectionPhase.LIVE);
        try {
            callEvent.accept(event);
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "A VoiceFlagEvent listener failed; moderating " + detection.playerName() + " anyway", e);
        }
        return !event.isCancelled();
    }

    private void act(Hit hit, Detection detection) {
        UtteranceKey key = hit.key();
        Services current = services;
        ModerationDecision decision;
        try {
            decision = current.moderation().evaluate(detection, clock.instant());
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Could not moderate speech from " + detection.playerName(), e);
            return;
        }
        if (decision.shouldDropActiveUtterance()) {
            dropUtterance(key);
        }
        switch (decision.outcome()) {
            case IGNORED, DUPLICATE -> {
            }
            case UNCONFIRMED -> reportUnconfirmed(hit, decision, current);
            case ACTED -> enforce(hit, decision, current);
        }
    }

    private void reportUnconfirmed(Hit hit, ModerationDecision decision, Services current) {
        unconfirmedCount.incrementAndGet();
        Detection detection = decision.detection();
        if (decision.staffAlertUnconfirmed()) {
            alertStaff(MessageKey.ALERTS_FLAGGED_UNCONFIRMED, alertValues(decision));
        }
        if (decision.discordAlertUnconfirmed()) {
            send(current.discord().sendFlag(flagPayload(hit, decision, ConfirmationState.UNCONFIRMED, null, nearbyConversation(hit))), "flag");
        }
        logger.info("[unconfirmed] " + detection.playerName() + " may have said " + String.join(", ", detection.matchedWords())
                + ". No action taken.");
    }

    private void enforce(Hit hit, ModerationDecision decision, Services current) {
        actionCount.incrementAndGet();
        Detection detection = decision.detection();
        UUID playerId = detection.playerId();
        FlagSeverity severity = decision.severity().orElse(FlagSeverity.MILD);
        strikeCounts.put(playerId, decision.strikeCount());
        if (decision.strikeRecorded()) {
            VoiceStrikeEvent event = new VoiceStrikeEvent(playerId, detection.playerName(), severity, decision.strikeCount(),
                    current.moderation().settings().flagThreshold(), decision.action().orElse(VoiceAction.REPORT),
                    detection.transcript(), detection.matchedWords());
            scheduler.runAsync(() -> callEvent.accept(event));
        }
        boolean sendDiscordFlag = decision.discordAlert()
                && (decision.action().orElse(null) != VoiceAction.REPORT || settings.discordNotifyReportOnly());
        List<ConversationLine> context = decision.mute() || sendDiscordFlag ? nearbyConversation(hit) : List.of();
        Map<String, String> values = alertValues(decision);
        if (decision.staffAlert()) {
            MessageKey alertKey = decision.action().orElse(VoiceAction.REPORT) == VoiceAction.REPORT
                    ? MessageKey.ALERTS_FLAGGED_REPORT
                    : MessageKey.ALERTS_FLAGGED;
            alertStaff(alertKey, values);
            logger.info(messages.plain(alertKey, values).replaceAll("\\s+", " ").trim());
        }
        if (decision.warn()) {
            tellPlayer(playerId, MessageKey.WARN_MESSAGE, Map.of("words", values.get("words"), "player", detection.playerName()));
        }
        if (decision.mute()) {
            short[] pcm = hit.pcm().length > 0 ? hit.pcm() : audioFor(hit.key());
            String category = decision.severity().map(s -> ViolationCategory.of(s).configKey()).orElse(null);
            autoMute(playerId, detection.playerName(), decision.muteDuration().orElse(null), AUTO_MUTE_REASON,
                    category, detection.transcript(), pcm, current, context);
        }
        decision.commandPlan().commands().forEach(this::runConsoleCommand);
        if (sendDiscordFlag) {
            send(current.discord().sendFlag(flagPayload(hit, decision, detection.confirmation(), decision.action().orElse(null), context)), "flag");
        }
    }

    private void runConsoleCommand(String command) {
        scheduler.runGlobal(() -> {
            try {
                consoleCommand.accept(command);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Custom command failed: " + command, e);
            }
        });
    }

    private void autoMute(
            UUID playerId,
            String playerName,
            @Nullable Duration duration,
            String reason,
            @Nullable String category,
            String transcript,
            short[] pcm,
            Services current,
            List<ConversationLine> context) {
        mutes.mutePlayer(playerId, playerName, duration, reason, AUTO_MODERATOR, true, category)
                .whenComplete((record, error) -> {
                    if (error != null) {
                        logger.log(Level.WARNING, "Could not voice-mute " + playerName, error);
                    } else if (record != null) {
                        alertStaff(MessageKey.ALERTS_MUTED, Map.of(
                                "player", playerName,
                                "duration", DurationParser.format(Optional.ofNullable(duration)),
                                "server", settings.serverId()));
                        String appealUrl = settings.appealUrl().trim();
                        if (!appealUrl.isEmpty()) {
                            tellPlayer(playerId, MessageKey.APPEAL_MESSAGE, Map.of("appeal_url", appealUrl));
                        }
                        send(current.discord().sendMute(MuteWebhookPayload.muted(
                                record, transcript, pcm.length == 0 ? null : pcm, clock.instant(), context)), "mute");
                    }
                });
    }

    private FlagWebhookPayload flagPayload(
            Hit hit, ModerationDecision decision, ConfirmationState state, @Nullable VoiceAction action, List<ConversationLine> context) {
        Detection detection = decision.detection();
        short[] pcm = hit.pcm().length > 0 ? hit.pcm() : audioFor(hit.key());
        return new FlagWebhookPayload(detection.playerId(), detection.playerName(), decision.severity().orElse(FlagSeverity.MILD),
                state, detection.matchedWords(), detection.transcript(), action, pcm.length == 0 ? null : pcm, clock.instant(), context);
    }

    private List<ConversationLine> nearbyConversation(Hit hit) {
        return speakers.recentConversation(hit.key().playerId(), hit.detectedAt(), clock.instant());
    }

    private void send(CompletableFuture<?> future, String kind) {
        future.whenComplete((result, error) -> {
            if (error != null) {
                logger.log(Level.WARNING, "Could not send the Discord " + kind + " webhook", error);
            }
        });
    }

    private Map<String, String> alertValues(ModerationDecision decision) {
        Detection detection = decision.detection();
        return Map.of(
                "player", detection.playerName(),
                "words", String.join(", ", detection.matchedWords()),
                "severity", decision.severity().map(value -> value.name().toLowerCase(Locale.ROOT)).orElse("none"),
                "action", decision.action().map(value -> value.name().toLowerCase(Locale.ROOT)).orElse("none"),
                "strikes", Integer.toString(decision.strikeCount()),
                "transcript", detection.transcript(),
                "server", settings.serverId());
    }

    private void alertStaff(MessageKey key, Map<String, String> values) {
        for (Player staff : players.onlinePlayers()) {
            scheduler.runForEntity(staff, () -> {
                if (staff.hasPermission(ALERTS_PERMISSION)) {
                    staff.sendMessage(messages.render(key, staff, values));
                }
            });
        }
    }

    private void tellPlayer(UUID playerId, MessageKey key, Map<String, String> values) {
        players.online(playerId).ifPresent(player -> scheduler.runForEntity(player,
                () -> player.sendMessage(messages.render(key, player, values))));
    }

    private void dropUtterance(UtteranceKey key) {
        ShardedAudioPipeline pipeline = audio;
        if (pipeline != null) {
            pipeline.dropUtterance(key.playerId(), key.utteranceId());
        }
        client().ifPresent(engine -> engine.sendDropUtterance(key.playerId(), key.utteranceId()));
    }

    private short[] audioFor(UtteranceKey key) {
        short[] finished = finalAudio.get(key);
        if (finished != null) {
            return finished;
        }
        PcmBuffer live = liveAudio.get(key);
        return live == null ? new short[0] : live.snapshot();
    }

    private void notifyDebug(IpcMessage.TranscriptResult result, WordlistMatchResult match) {
        String kind = result.isFinal() ? "final" : "live";
        sendDebug(result.playerId(), DEBUG_TEMPLATE, kind + " " + result.latencyMs() + "ms",
                result.text().isBlank() ? "(silence)" : result.text(),
                match.hasMatches() ? "matched: " + String.join(", ", match.matchedWords()) : "");
    }

    private void notifyVerifyDebug(IpcMessage.TranscriptResult result, ConfirmationState effectiveState) {
        String kind = "verify " + effectiveState.name().toLowerCase(Locale.ROOT);
        String template = effectiveState == ConfirmationState.CONFIRMED
                ? DEBUG_VERIFY_CONFIRMED_TEMPLATE
                : DEBUG_VERIFY_UNCONFIRMED_TEMPLATE;
        sendDebug(result.playerId(), template, kind + " " + result.latencyMs() + "ms",
                result.text().isBlank() ? "(silence)" : result.text(), "");
    }

    private void notifyTagDebug(IpcMessage.AudioTagResult result) {
        String summary = result.topTags().stream().limit(3)
                .map(tag -> tag.name() + " " + percent(tag.score()))
                .reduce((a, b) -> a + ", " + b).orElse("(none)");
        sendDebug(result.playerId(), DEBUG_TEMPLATE, "tags " + result.latencyMs() + "ms", summary,
                result.musicScore() >= settings.musicSpam().threshold() ? "music " + percent(result.musicScore()) : "");
    }

    private void notifyAcousticDebug(AcousticAbuseEvent event) {
        String info = event.detail().isBlank() ? event.kind().label() : event.kind().label() + " (" + event.detail() + ")";
        sendDebug(event.playerId(), DEBUG_TEMPLATE, "audio", info,
                event.score() > 0 ? percent(event.score()) : percent(AcousticAbuseEvent.peakLevel(event.peakRms())));
    }

    private void sendDebug(UUID playerId, String template, String kind, String text, String words) {
        Set<CommandSender> viewers = debugViewers.get(playerId);
        if (viewers == null || viewers.isEmpty()) {
            return;
        }
        Map<String, String> values = Map.of("kind", kind, "player", nameOf(playerId), "text", text, "words", words);
        for (CommandSender viewer : viewers) {
            if (viewer instanceof Player player) {
                scheduler.runForEntity(player, () -> player.sendMessage(messages.renderTemplate(template, player, values)));
            } else {
                viewer.sendMessage(messages.renderTemplate(template, null, values));
            }
        }
    }

    private String nameOf(UUID playerId) {
        return players.nameOf(playerId).orElse(playerId.toString());
    }

    private static Map<String, WordMatch> strongestByWord(WordlistMatchResult match) {
        Map<String, WordMatch> best = new LinkedHashMap<>();
        for (WordMatch hit : match.matches()) {
            best.merge(hit.word(), hit, (a, b) -> a.severity().isAtLeast(b.severity()) ? a : b);
        }
        return best;
    }

    private static Map<String, String> toMatchTexts(String transcript, WordlistMatchResult match) {
        Map<String, String> texts = new LinkedHashMap<>();
        strongestByWord(match).forEach((word, hit) -> texts.put(word, transcript.substring(hit.startIndex(), hit.endIndex())));
        return Map.copyOf(texts);
    }

    private static Map<String, String> toMatchSources(WordlistMatchResult match) {
        Map<String, String> sources = new LinkedHashMap<>();
        strongestByWord(match).forEach((word, hit) -> sources.put(word, hit.language()));
        return Map.copyOf(sources);
    }

    private static List<MatchedWord> toMatches(WordlistMatchResult match) {
        List<MatchedWord> words = new ArrayList<>();
        strongestByWord(match).forEach((word, hit) -> words.add(new MatchedWord(word, hit.severity())));
        return List.copyOf(words);
    }
}
