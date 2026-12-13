package dev.voicewarden.plugin;

import dev.voicewarden.api.VoiceWardenAPI;
import dev.voicewarden.api.VoiceWardenProvider;
import dev.voicewarden.core.audio.AudioPipelineStats;
import dev.voicewarden.core.audio.ConcentusOpusAudioDecoder;
import dev.voicewarden.core.audio.RollingOpusBuffer;
import dev.voicewarden.core.audio.ShardedAudioPipeline;
import dev.voicewarden.core.config.VoiceWardenConfig;
import dev.voicewarden.core.discord.DiscordWebhookClient;
import dev.voicewarden.core.discord.DiscordWebhookConfig;
import dev.voicewarden.core.ipc.EngineClient;
import dev.voicewarden.core.ipc.EngineLogSink;
import dev.voicewarden.core.ipc.EngineProcessConfig;
import dev.voicewarden.core.ipc.EngineProcessSupervisor;
import dev.voicewarden.core.ipc.EngineResultListener;
import dev.voicewarden.core.ipc.EngineSupervisorListener;
import dev.voicewarden.core.ipc.IpcAuthToken;
import dev.voicewarden.core.ipc.IpcMessage;
import dev.voicewarden.core.moderation.ConsentStore;
import dev.voicewarden.core.moderation.ModerationEngine;
import dev.voicewarden.core.moderation.TranscriptBuffer;
import dev.voicewarden.core.storage.ResilientStorageManager;
import dev.voicewarden.core.storage.StorageConfig;
import dev.voicewarden.core.storage.StorageProvider;
import dev.voicewarden.core.wordlist.RuleMatcher;
import dev.voicewarden.core.wordlist.WordlistRegistry;
import dev.voicewarden.plugin.command.AdminRuntime;
import dev.voicewarden.plugin.command.ReportInboxCommand;
import dev.voicewarden.plugin.command.ReportVoiceCommand;
import dev.voicewarden.plugin.command.UpdateChecker;
import dev.voicewarden.plugin.command.ViewReportCommand;
import dev.voicewarden.plugin.command.VoiceConsentCommand;
import dev.voicewarden.plugin.command.VoiceWardenCommand;
import dev.voicewarden.plugin.consent.BedrockConsentForms;
import dev.voicewarden.plugin.consent.ConsentManager;
import dev.voicewarden.plugin.consent.ConsentMenuListener;
import dev.voicewarden.plugin.consent.JavaConsentMenu;
import dev.voicewarden.plugin.mute.BukkitPlayerDirectory;
import dev.voicewarden.plugin.mute.MuteMirror;
import dev.voicewarden.plugin.mute.NativeMuteService;
import dev.voicewarden.plugin.mute.StrikeCountCache;
import dev.voicewarden.plugin.pipeline.ConfigBridges;
import dev.voicewarden.plugin.pipeline.EngineBinaryExtractor;
import dev.voicewarden.plugin.pipeline.PluginFiles;
import dev.voicewarden.plugin.pipeline.StorageStrikePersistence;
import dev.voicewarden.plugin.pipeline.VoiceModerationPipeline;
import dev.voicewarden.plugin.placeholder.PlaceholderExpansionRegistrar;
import dev.voicewarden.plugin.report.ChestReportMenus;
import dev.voicewarden.plugin.report.ReportMenuHolder;
import dev.voicewarden.plugin.report.VoiceReportManager;
import dev.voicewarden.plugin.scheduler.PaperFoliaScheduler;
import dev.voicewarden.plugin.scheduler.TaskScheduler;
import dev.voicewarden.plugin.text.MessageRenderer;
import dev.voicewarden.plugin.text.PlaceholderHook;
import dev.voicewarden.plugin.voice.SpeakerContextTracker;
import dev.voicewarden.plugin.voice.VoiceAudioSink;
import dev.voicewarden.plugin.voice.VoiceBackendManager;
import dev.voicewarden.plugin.voice.VoicePacketPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

public final class VoiceWardenPlugin extends JavaPlugin implements AdminRuntime {

    public static final Duration TRANSCRIPT_PRUNE_PERIOD = Duration.ofMinutes(1);
    public static final long BYPASS_REFRESH_TICKS = 20L * 30;
    public static final Duration OLD_WEBHOOK_CLIENT_GRACE = Duration.ofSeconds(60);
    public static final Duration STARTUP_HOOK_VERIFY_DELAY = Duration.ofSeconds(2);

    private final Object engineLock = new Object();
    private final Object reloadLock = new Object();
    private final List<Runnable> shutdownHooks = new ArrayList<>();
    private final AtomicLong engineGeneration = new AtomicLong();

    private Path dataFolder;
    private Clock clock;
    private TaskScheduler scheduler;
    private volatile VoiceWardenConfig config;
    private StorageConfig storageConfig;
    private ResilientStorageManager storage;
    private volatile DiscordWebhookClient discord;
    private WordlistRegistry wordlist;
    private TranscriptBuffer transcripts;
    private RollingOpusBuffer recentAudio;
    private SpeakerContextTracker speakers;
    private MessageRenderer messages;
    private BukkitPlayerDirectory players;
    private StrikeCountCache strikeCounts;
    private ConsentManager consent;
    private NativeMuteService mutes;
    private volatile ModerationEngine moderation;
    private VoiceReportManager reports;
    private VoiceModerationPipeline pipeline;
    private ShardedAudioPipeline audio;
    private VoiceBackendManager voice;
    private UpdateChecker updates;
    private volatile EngineProcessSupervisor supervisor;
    private volatile String engineState = "starting";
    private volatile boolean shuttingDown;
    private volatile Runnable placeholderUnregister = () -> { };

    @Override
    public void onEnable() {
        dataFolder = getDataFolder().toPath();
        clock = Clock.systemDefaultZone();
        scheduler = new PaperFoliaScheduler(this);
        PluginFiles.Loaded loaded;
        try {
            loaded = PluginFiles.load(dataFolder);
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "Could not load the VoiceWarden configuration. The plugin is disabled.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        loaded.notices().forEach(getLogger()::info);
        loaded.warnings().forEach(getLogger()::warning);
        config = loaded.config();
        PluginManager pluginManager = getServer().getPluginManager();

        storageConfig = config.storage().withDataDirectory(dataFolder.resolve(ConfigBridges.DATA_DIRECTORY));
        storage = ResilientStorageManager.create(storageConfig);
        CompletableFuture<Boolean> storageReady = storage.start();
        discord = new DiscordWebhookClient(config.discord().withServerName(config.serverId()));
        wordlist = new WordlistRegistry(loaded.wordlist());
        transcripts = new TranscriptBuffer(Duration.ofSeconds(config.transcripts().retentionSeconds()), config.transcripts().maxLinesPerPlayer());
        recentAudio = new RollingOpusBuffer(Duration.ZERO);
        speakers = new SpeakerContextTracker(transcripts, config.transcripts(), clock);
        messages = new MessageRenderer(loaded.messages(), PlaceholderHook.detect(config.placeholderApiEnabled()));
        players = new BukkitPlayerDirectory(getServer());

        ConsentStore consentStore = new ConsentStore(dataFolder.resolve(PluginFiles.CONSENT_FILE));
        try {
            consentStore.load().forEach(getLogger()::warning);
        } catch (IOException e) {
            getLogger().log(Level.WARNING, "Could not read " + PluginFiles.CONSENT_FILE + "; everyone is asked for consent again", e);
        }
        consent = new ConsentManager(consentStore, config.consent(), scheduler, players, messages, new JavaConsentMenu(messages)::open,
                BedrockConsentForms.detect(messages, scheduler), clock, playerId -> {
                    ShardedAudioPipeline current = audio;
                    if (current != null) {
                        current.removePlayer(playerId);
                    }
                    recentAudio.clear(playerId);
                }, getLogger());

        strikeCounts = new StrikeCountCache(
                (playerId, since) -> storage.countActiveStrikes(playerId, since, config.moderation().networkStrikes()),
                scheduler::runAsync, clock, config.moderation().window(), StrikeCountCache.DEFAULT_MAX_AGE);
        mutes = new NativeMuteService(config.mutes(), storage, scheduler, players, messages, pluginManager::callEvent,
                MuteMirror.detectLuckPerms(), strikeCounts, consent::isMonitoringAllowed, clock, config.serverId(), getLogger());
        mutes.start();

        moderation = buildModeration(config);
        reports = new VoiceReportManager(config.voiceReport(), transcripts, recentAudio, ConcentusOpusAudioDecoder::new, speakers, storage,
                payload -> discord.sendReport(payload), scheduler,
                players, messages, new ChestReportMenus(messages), clock, ZoneId.systemDefault(), config.serverId(), getLogger());

        pipeline = new VoiceModerationPipeline(
                VoiceModerationPipeline.Settings.from(config),
                new VoiceModerationPipeline.Services(moderation, discord),
                scheduler, players, messages, wordlist, transcripts, speakers, strikeCounts, mutes,
                pluginManager::callEvent, Bukkit::isPrimaryThread,
                command -> getServer().dispatchCommand(getServer().getConsoleSender(), command),
                clock, getLogger());
        audio = new ShardedAudioPipeline(ConfigBridges.effectiveAudioConfig(config), pipeline);
        pipeline.bindAudio(audio);
        pipeline.start();

        voice = new VoiceBackendManager(mutes, consent, VoiceAudioSink.of(audio, recentAudio, speakers, clock),
                new VoicePacketPolicy.Settings(config.mutes().block(), config.monitorGroups()),
                pluginManager::isPluginEnabled, VoiceBackendManager.bukkitAdapters(getServer(), getLogger()), getLogger());
        voice.start(config.voiceBackend());
        mutes.updateMirrorTargets(mirrorTargetsFor(config.voiceBackend(), voice));
        storageReady.thenCompose(ignored -> mutes.loadActiveMutes()).whenComplete((count, error) -> {
            if (error != null) {
                getLogger().log(Level.WARNING, "Could not load active voice mutes from storage", error);
            } else if (count > 0) {
                getLogger().info("Loaded " + count + " active voice mutes.");
            }
        });

        VoiceWardenProvider.register(mutes);
        getServer().getServicesManager().register(VoiceWardenAPI.class, mutes, this, ServicePriority.Normal);
        String pluginVersion = getPluginMeta().getVersion();
        placeholderUnregister = PlaceholderExpansionRegistrar.registerIfPresent(
                config.placeholderApiEnabled(), mutes, consent, pluginVersion, getLogger());
        logDiscordAudioNotice(config);

        pluginManager.registerEvents(new PluginListeners(), this);
        pluginManager.registerEvents(new ConsentMenuListener(consent), this);
        registerCommands();

        scheduler.runAsyncFixedRate(() -> {
            Instant now = clock.instant();
            transcripts.prune(now);
            speakers.prune(now);
            reports.pruneAudio();
        }, TRANSCRIPT_PRUNE_PERIOD, TRANSCRIPT_PRUNE_PERIOD);
        scheduler.runGlobalFixedRate(() -> voice.refreshBypass(players.onlinePlayers(), scheduler), BYPASS_REFRESH_TICKS, BYPASS_REFRESH_TICKS);
        scheduler.runGlobalFixedRate(() -> speakers.refresh(players.onlinePlayers(), scheduler),
                SpeakerContextTracker.REFRESH_TICKS, SpeakerContextTracker.REFRESH_TICKS);

        updates = new UpdateChecker(UpdateChecker.DEFAULT_RELEASES_URI, pluginVersion, UpdateChecker.DEFAULT_TIMEOUT);
        runScheduledUpdateCheck();
        scheduler.runAsyncFixedRate(this::runScheduledUpdateCheck,
                UpdateChecker.PERIODIC_CHECK_INTERVAL, UpdateChecker.PERIODIC_CHECK_INTERVAL);
        long initialGen = engineGeneration.incrementAndGet();
        scheduler.runAsync(() -> startEngine(config, true, initialGen));
    }

    @Override
    public void onDisable() {
        synchronized (reloadLock) {
            shuttingDown = true;
            engineGeneration.incrementAndGet();
        }
        quietly("unregister the API", () -> {
            getServer().getServicesManager().unregisterAll(this);
            VoiceWardenProvider.unregister();
        });
        quietly("unregister placeholders", placeholderUnregister);
        quietly("unhook voice chat", voice, VoiceBackendManager::shutdown);
        quietly("stop the audio pipeline", audio, ShardedAudioPipeline::close);
        quietly("clear buffered report audio", recentAudio, RollingOpusBuffer::clearAll);
        quietly("stop the moderation pipeline", pipeline, VoiceModerationPipeline::close);
        quietly("stop the speech engine", this::stopEngine);
        quietly("stop mute tasks", mutes, NativeMuteService::stop);
        quietly("stop the update checker", updates, UpdateChecker::close);
        quietly("cancel scheduled tasks", scheduler, TaskScheduler::cancelAll);
        synchronized (shutdownHooks) {
            shutdownHooks.forEach(hook -> quietly("close a replaced client", hook));
            shutdownHooks.clear();
        }
        quietly("close the Discord client", discord, DiscordWebhookClient::close);
        quietly("close storage", storage, ResilientStorageManager::close);
        quietly("deregister bundled JDBC drivers", this::deregisterOwnedJdbcDrivers);
    }

    private void deregisterOwnedJdbcDrivers() {
        ClassLoader ownLoader = VoiceWardenPlugin.class.getClassLoader();
        Enumeration<Driver> drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements()) {
            Driver driver = drivers.nextElement();
            if (driver.getClass().getClassLoader() == ownLoader) {
                try {
                    DriverManager.deregisterDriver(driver);
                } catch (SQLException e) {
                    getLogger().log(Level.WARNING, "Could not deregister JDBC driver " + driver.getClass().getName(), e);
                }
            }
        }
    }

    @Override
    public ReloadResult reload() {
        synchronized (reloadLock) {
            if (shuttingDown) {
                return ReloadResult.failed("VoiceWarden is shutting down.");
            }
            PluginFiles.Loaded loaded;
            DiscordWebhookConfig nextDiscord;
            StorageConfig nextStorage;
            VoiceModerationPipeline.Settings nextSettings;
            try {
                loaded = PluginFiles.load(dataFolder);
                Optional<String> fatal = loaded.unreadableFile();
                if (fatal.isPresent()) {
                    return ReloadResult.failed(fatal.get());
                }
                nextDiscord = loaded.config().discord().withServerName(loaded.config().serverId());
                nextStorage = loaded.config().storage().withDataDirectory(dataFolder.resolve(ConfigBridges.DATA_DIRECTORY));
                nextSettings = VoiceModerationPipeline.Settings.from(loaded.config());
            } catch (IOException | RuntimeException e) {
                getLogger().log(Level.WARNING, "Reload failed; keeping the previous settings", e);
                return ReloadResult.failed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            VoiceWardenConfig previous = config;
            VoiceWardenConfig next = loaded.config();
            List<String> notes = new ArrayList<>(loaded.warnings());
            loaded.notices().forEach(getLogger()::info);
            loaded.warnings().forEach(getLogger()::warning);

            messages.update(loaded.messages(), PlaceholderHook.detect(next.placeholderApiEnabled()));
            wordlist.reload(loaded.wordlist());
            if (!nextDiscord.equals(discord.config())) {
                DiscordWebhookClient old = discord;
                discord = new DiscordWebhookClient(nextDiscord);
                retireLater(old::close);
            }
            if (moderationChanged(previous, next)) {
                moderation = buildModeration(next);
            }
            config = next;
            pipeline.update(nextSettings, new VoiceModerationPipeline.Services(moderation, discord));
            audio.updateConfig(ConfigBridges.effectiveAudioConfig(next));
            mutes.updateConfig(next.mutes());
            strikeCounts.setWindow(next.moderation().window());
            consent.onConfigReload(next.consent(), players.onlinePlayers());
            reports.updateConfig(next.voiceReport());
            speakers.updateConfig(next.transcripts());
            voice.updateSettings(new VoicePacketPolicy.Settings(next.mutes().block(), next.monitorGroups()));
            if (previous.placeholderApiEnabled() != next.placeholderApiEnabled()) {
                boolean enablePlaceholders = next.placeholderApiEnabled();
                String version = getPluginMeta().getVersion();
                scheduler.runGlobal(() -> {
                    Runnable previousUnregister = placeholderUnregister;
                    placeholderUnregister = () -> { };
                    quietly("unregister placeholders", previousUnregister);
                    if (!shuttingDown && enablePlaceholders) {
                        placeholderUnregister = PlaceholderExpansionRegistrar.registerIfPresent(
                                true, mutes, consent, version, getLogger());
                    }
                });
            }
            if (hasDiscordAudioUpload(next) && !hasDiscordAudioUpload(previous)) {
                logDiscordAudioNotice(next);
            }
            if (previous.voiceBackend() != next.voiceBackend()) {
                scheduler.runGlobal(() -> {
                    voice.start(next.voiceBackend());
                    mutes.updateMirrorTargets(mirrorTargetsFor(next.voiceBackend(), voice));
                });
            }
            if (voice.requiresRestartFor(next.voiceBackend())) {
                notes.add("Simple Voice Chat can only be hooked during server startup. Restart the server to activate it.");
            }
            voice.refreshBypass(players.onlinePlayers(), scheduler);

            if (!nextStorage.equals(storageConfig)) {
                notes.add("Storage settings changed. Restart the server to connect with them.");
            }
            if (!previous.transcripts().sameRetention(next.transcripts())) {
                notes.add("Transcript retention changed. Restart the server to apply it.");
            }
            if (!previous.serverId().equals(next.serverId())) {
                notes.add("server_id changed. Restart the server so mutes and reports use the new id.");
            }
            EngineProcessSupervisor currentSupervisor = supervisor;
            EngineProcessSupervisor.State supervisorState = currentSupervisor == null ? null : currentSupervisor.state();
            boolean engineConfigChanged = ConfigBridges.engineRestartNeeded(previous, next);
            if (ConfigBridges.engineRestartNeeded(previous, next, supervisorState)) {
                notes.add(engineConfigChanged
                        ? "Restarting the speech engine with the new settings."
                        : "Restarting the stopped speech engine.");
                long gen = engineGeneration.incrementAndGet();
                scheduler.runAsync(() -> startEngine(next, false, gen));
            }
            return ReloadResult.ok(notes);
        }
    }

    @Override
    public NativeMuteService mutes() {
        return mutes;
    }

    @Override
    public ModerationEngine moderation() {
        return moderation;
    }

    @Override
    public DiscordWebhookClient discord() {
        return discord;
    }

    @Override
    public StorageProvider storage() {
        return storage;
    }

    @Override
    public StorageStatus storageStatus() {
        return new StorageStatus(storage.description(), storage.isAvailable(), storage.pendingWriteCount(), storage.lastFailure());
    }

    @Override
    public VoiceModerationPipeline pipeline() {
        return pipeline;
    }

    @Override
    public Optional<AudioPipelineStats> audioStats() {
        return audio == null ? Optional.empty() : Optional.of(audio.stats());
    }

    @Override
    public String engineState() {
        EngineProcessSupervisor current = supervisor;
        if (current == null) {
            return engineState;
        }
        String pid = current.pid().isPresent() ? ", pid " + current.pid().getAsLong() : "";
        return current.state().label() + pid + ", " + current.restartCount() + " restarts";
    }

    @Override
    public List<String> voiceBackends() {
        return voice.activeBackends();
    }

    @Override
    public List<String> pendingRestartVoiceBackends() {
        return voice.pendingRestartBackends();
    }

    @Override
    public RuleMatcher rules() {
        return wordlist.matcher();
    }

    @Override
    public Duration defaultMuteDuration() {
        return config.muteLadder().fallbackDuration();
    }

    @Override
    public UpdateChecker updates() {
        return updates;
    }

    @Override
    public Path updateFolder() {
        return getServer().getUpdateFolderFile().toPath();
    }

    private void runScheduledUpdateCheck() {
        VoiceWardenConfig current = config;
        if (current == null || updates == null) {
            return;
        }
        if (current.autoUpdateEnabled()) {
            updates.stageUpdate(updateFolder()).whenComplete((result, error) -> {
                if (error != null || result == null) {
                    getLogger().log(Level.WARNING, "Auto-update staging failed", error);
                    return;
                }
                switch (result.status()) {
                    case STAGED -> getLogger().info("VoiceWarden " + result.latest()
                            + " has been downloaded to plugins/update/" + result.fileName()
                            + ". Restart the server to apply it.");
                    case ALREADY_STAGED -> getLogger().info("VoiceWarden " + result.latest()
                            + " is already staged in plugins/update/" + result.fileName()
                            + ". Restart the server to apply it.");
                    case FAILED -> getLogger().warning("Auto-update check failed: " + result.message());
                    case UP_TO_DATE -> {
                    }
                }
            });
            return;
        }
        if (current.updateCheckEnabled()) {
            updates.check().whenComplete((result, error) -> {
                if (error != null || result == null) {
                    getLogger().log(Level.WARNING, "Update check failed", error);
                    return;
                }
                if (result.status() == UpdateChecker.Status.UPDATE_AVAILABLE) {
                    getLogger().info("VoiceWarden " + result.latest() + " is available. You are running "
                            + result.current() + ". Run /vw update to stage it.");
                }
            });
        }
    }

    @Override
    public ConsentManager consent() {
        return consent;
    }

    private static Set<MuteMirror.Target> mirrorTargetsFor(VoiceWardenConfig.VoiceBackend configured, VoiceBackendManager backends) {
        EnumSet<MuteMirror.Target> targets = EnumSet.noneOf(MuteMirror.Target.class);
        for (VoiceBackendManager.Backend backend : backends.activeBackendKinds()) {
            switch (backend) {
                case SVC -> targets.add(MuteMirror.Target.SVC);
                case PLASMOVOICE -> targets.add(MuteMirror.Target.PLASMOVOICE);
            }
        }
        if (targets.isEmpty()) {
            switch (configured) {
                case PLASMOVOICE -> targets.add(MuteMirror.Target.PLASMOVOICE);
                case SVC, AUTO -> targets.add(MuteMirror.Target.SVC);
            }
        }
        return Set.copyOf(targets);
    }

    private ModerationEngine buildModeration(VoiceWardenConfig source) {
        return ModerationEngine.create(source.moderation(), source.muteLadder(), source.commands(),
                new StorageStrikePersistence(storage, source.serverId(), source.moderation().networkStrikes()));
    }

    private static boolean hasDiscordAudioUpload(VoiceWardenConfig cfg) {
        return cfg.voiceReport().audioCaptureEnabled()
                || (cfg.discord().flagWebhook().enabled() && cfg.discord().flagWebhook().includeAudio())
                || (cfg.discord().muteWebhook().enabled() && cfg.discord().muteWebhook().includeAudio());
    }

    private void logDiscordAudioNotice(VoiceWardenConfig cfg) {
        if (hasDiscordAudioUpload(cfg)) {
            getLogger().info("Discord audio clip uploads are enabled. Review privacy-msg and consent.bedrock.content "
                    + "in messages.yml so players are informed that reported or flagged audio clips may be sent to Discord.");
        }
    }

    private static boolean moderationChanged(VoiceWardenConfig previous, VoiceWardenConfig next) {
        return !previous.moderation().equals(next.moderation())
                || !previous.muteLadder().equals(next.muteLadder())
                || !previous.commands().equals(next.commands())
                || !previous.serverId().equals(next.serverId());
    }

    private void startEngine(VoiceWardenConfig source, boolean extract, long generation) {
        synchronized (engineLock) {
            if (shuttingDown || engineGeneration.get() != generation) {
                return;
            }
            stopEngine();
            Path jar = EngineBinaryExtractor.target(dataFolder);
            try {
                if (extract || !Files.isRegularFile(jar)) {
                    EngineBinaryExtractor.Result result = EngineBinaryExtractor.extract(
                            () -> VoiceWardenPlugin.class.getResourceAsStream(EngineBinaryExtractor.RESOURCE), jar);
                    if (result == EngineBinaryExtractor.Result.EXTRACTED) {
                        getLogger().info("Installed the speech engine at " + dataFolder.relativize(jar) + ".");
                    }
                }
                if (!Files.isRegularFile(jar)) {
                    engineState = "not installed";
                    getLogger().severe("The speech engine is missing from this VoiceWarden jar. Voice is not transcribed.");
                    return;
                }
                if (shuttingDown || engineGeneration.get() != generation) {
                    return;
                }
                Files.createDirectories(ConfigBridges.modelsDirectory(source.engine(), dataFolder));
                EngineProcessConfig processConfig = ConfigBridges.engineProcess(source, dataFolder, jar, ConfigBridges.engineEndpoint(dataFolder));
                GenerationBridge bridge = new GenerationBridge(generation);
                EngineProcessSupervisor next = new EngineProcessSupervisor(
                        processConfig, IpcAuthToken.generate(), bridge, bridge, engineLogs());
                next.start();
                supervisor = next;
                getLogger().info("Starting the speech engine (" + source.engine().profile() + ", " + source.engine().threads() + " threads).");
            } catch (IOException | RuntimeException e) {
                engineState = "failed to start: " + e.getMessage();
                getLogger().log(Level.SEVERE, "Could not start the speech engine. Voice is not transcribed.", e);
            }
        }
    }

    private final class GenerationBridge implements EngineResultListener, EngineSupervisorListener {
        private final long generation;

        GenerationBridge(long generation) {
            this.generation = generation;
        }

        private void ifCurrent(Runnable action) {
            if (!shuttingDown && engineGeneration.get() == generation) {
                action.run();
            }
        }

        @Override
        public void onTranscript(IpcMessage.TranscriptResult result) {
            ifCurrent(() -> pipeline.onTranscript(result));
        }

        @Override
        public void onAudioTag(IpcMessage.AudioTagResult result) {
            ifCurrent(() -> pipeline.onAudioTag(result));
        }

        @Override
        public void onDisconnected(Throwable cause) {
            ifCurrent(() -> pipeline.onDisconnected(cause));
        }

        @Override
        public void onEngineLoading(EngineClient engineClient, long pid) {
            ifCurrent(() -> pipeline.onEngineLoading(engineClient, pid));
        }

        @Override
        public void onEngineReady(EngineClient engineClient, long pid) {
            ifCurrent(() -> pipeline.onEngineReady(engineClient, pid));
        }

        @Override
        public void onEngineLost(long pid, String reason) {
            ifCurrent(() -> pipeline.onEngineLost(pid, reason));
        }

        @Override
        public void onRestartScheduled(int restartsInWindow, Duration delay) {
            ifCurrent(() -> pipeline.onRestartScheduled(restartsInWindow, delay));
        }

        @Override
        public void onGaveUp(String reason) {
            ifCurrent(() -> pipeline.onGaveUp(reason));
        }
    }

    private final class PluginListeners implements Listener {

        @EventHandler(priority = EventPriority.MONITOR)
        public void onServerLoad(ServerLoadEvent event) {
            voice.onServerLoad();
            scheduler.runAsyncDelayed(() -> scheduler.runGlobal(() -> {
                if (shuttingDown) {
                    return;
                }
                voice.verifyStartupHooks();
                mutes.updateMirrorTargets(mirrorTargetsFor(config.voiceBackend(), voice));
            }), STARTUP_HOOK_VERIFY_DELAY);
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            mutes.onJoin(event.getPlayer());
            voice.refreshBypass(event.getPlayer());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            UUID id = event.getPlayer().getUniqueId();
            mutes.onQuit(id);
            voice.forget(id);
            pipeline.onPlayerQuit(id);
        }

        @EventHandler(priority = EventPriority.LOWEST)
        public void onReportClick(InventoryClickEvent event) {
            if (!(event.getView().getTopInventory().getHolder(false) instanceof ReportMenuHolder holder)) {
                return;
            }
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player && event.getRawSlot() < event.getView().getTopInventory().getSize()) {
                reports.onMenuClick(player, holder, event.getRawSlot());
            }
        }

        @EventHandler(priority = EventPriority.LOWEST)
        public void onReportDrag(InventoryDragEvent event) {
            if (event.getView().getTopInventory().getHolder(false) instanceof ReportMenuHolder) {
                event.setCancelled(true);
            }
        }
    }

    private void stopEngine() {
        synchronized (engineLock) {
            EngineProcessSupervisor current = supervisor;
            supervisor = null;
            if (current != null) {
                engineState = "stopped";
                current.close();
            }
        }
    }

    private EngineLogSink engineLogs() {
        return (stream, pid, line) -> {
            if (isBenignEngineStderr(stream, line)) {
                return;
            }
            if (line.contains(" ERROR ") || line.contains(" WARN ")) {
                getLogger().warning("[engine] " + line);
            } else if (stream == EngineLogSink.Stream.STDERR && !line.contains(" INFO ") && !line.contains(" DEBUG ")) {
                getLogger().warning("[engine] " + line);
            } else {
                getLogger().info("[engine] " + line);
            }
        };
    }

    static boolean isBenignEngineStderr(EngineLogSink.Stream stream, String line) {
        if (stream != EngineLogSink.Stream.STDERR || line == null) {
            return false;
        }
        String trimmed = line.trim();
        return (trimmed.contains("sherpa-onnx/jni/") && trimmed.endsWith("config:"))
                || trimmed.startsWith("VadModelConfig(")
                || trimmed.startsWith("AudioTaggingConfig(");
    }

    private void retireLater(Runnable close) {
        synchronized (shutdownHooks) {
            shutdownHooks.add(close);
        }
        scheduler.runAsyncDelayed(() -> {
            boolean pending;
            synchronized (shutdownHooks) {
                pending = shutdownHooks.remove(close);
            }
            if (pending) {
                close.run();
            }
        }, OLD_WEBHOOK_CLIENT_GRACE);
    }

    private void registerCommands() {
        command("voicewarden", new VoiceWardenCommand(this, players, messages, scheduler, clock, getLogger()));
        command("voiceconsent", new VoiceConsentCommand(consent, messages, scheduler));
        command("reportvoice", new ReportVoiceCommand(reports, mutes::resolveTarget, players, messages, scheduler));
        command("viewreport", new ViewReportCommand(reports, mutes::resolveTarget, players, messages, scheduler));
        command("reportinbox", new ReportInboxCommand(reports, messages, scheduler));
    }

    private <T extends CommandExecutor & TabCompleter> void command(String name, T handler) {
        PluginCommand command = Objects.requireNonNull(getCommand(name), () -> name + " is missing from plugin.yml");
        command.setExecutor(handler);
        command.setTabCompleter(handler);
    }

    private <T> void quietly(String action, @Nullable T target, Consumer<T> task) {
        if (target != null) {
            quietly(action, () -> task.accept(target));
        }
    }

    private void quietly(String action, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException | LinkageError e) {
            getLogger().log(Level.WARNING, "Could not " + action + " while disabling", e);
        }
    }
}
