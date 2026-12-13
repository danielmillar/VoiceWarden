package dev.voicewarden.plugin.mute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.voicewarden.api.VoiceMuteRecord;
import dev.voicewarden.api.event.VoiceMuteEvent;
import dev.voicewarden.api.event.VoiceUnmuteEvent;
import dev.voicewarden.core.config.MutesConfig;
import dev.voicewarden.core.storage.InMemoryFallbackStore;
import dev.voicewarden.plugin.FakePlayers;
import dev.voicewarden.plugin.ManualScheduler;
import dev.voicewarden.plugin.MutableClock;
import dev.voicewarden.plugin.TestMessages;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

class NativeMuteServiceTest {

    private static final Instant START = Instant.parse("2026-11-24T12:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final ManualScheduler scheduler = new ManualScheduler();
    private final FakePlayers players = new FakePlayers();
    private final InMemoryFallbackStore storage = new InMemoryFallbackStore("server-1");
    private final List<Event> events = new ArrayList<>();
    private final RecordingMirror mirror = new RecordingMirror(false);

    static MutesConfig config(MutesConfig.Enforcement enforcement, boolean mirror, MutesConfig.Indicator indicator) {
        return new MutesConfig(enforcement, mirror,
                new MutesConfig.Block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), indicator, true, 30);
    }

    private NativeMuteService service(MutesConfig config, MuteMirror luckPerms) {
        StrikeCountCache strikes = new StrikeCountCache(
                (id, since) -> storage.countActiveStrikes(id, since, false), scheduler::runAsync, clock, Duration.ofMinutes(10), Duration.ofSeconds(30));
        return new NativeMuteService(config, storage, scheduler, players, TestMessages.renderer(), events::add,
                luckPerms, strikes, id -> true, clock, "server-1", Logger.getLogger("test"));
    }

    private NativeMuteService service() {
        return service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.ACTION_BAR), mirror);
    }

    private long unmuteEvents(boolean expired) {
        return events.stream().filter(e -> e instanceof VoiceUnmuteEvent u && u.isExpired() == expired).count();
    }

    @Test
    void mutingAnOnlinePlayerBlocksVoicePersistsAndFiresEvent() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service();

        VoiceMuteRecord record = mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "slurs", "Mod").join();

        assertTrue(mutes.isMuted(steve.getUniqueId()));
        assertTrue(mutes.isVoiceBlocked(steve.getUniqueId()));
        assertEquals("5m", mutes.getFormattedMuteRemaining(steve.getUniqueId()));
        assertEquals(record, storage.findActiveMute(steve.getUniqueId(), START).orElseThrow());
        assertEquals(1, events.stream().filter(VoiceMuteEvent.class::isInstance).count());
        verify(steve, atLeastOnce()).sendMessage(any(Component.class));
        verify(steve, atLeastOnce()).sendActionBar(any(Component.class));
    }

    @Test
    void permanentMuteReportsPermanentAndNoRemainingDuration() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service();
        mutes.mutePlayer(steve.getUniqueId(), "Steve", null, "spam", "Mod").join();
        clock.advance(Duration.ofDays(400));
        mutes.sweepExpired();
        assertTrue(mutes.isMuted(steve.getUniqueId()));
        assertEquals("Permanent", mutes.getFormattedMuteRemaining(steve.getUniqueId()));
        assertTrue(mutes.getRemainingMute(steve.getUniqueId()).isEmpty());
    }

    @Test
    void offlineMuteAppliesWhenThePlayerJoins() {
        KnownPlayer alex = players.addOffline("Alex");
        NativeMuteService mutes = service();
        KnownPlayer resolved = mutes.resolveTarget("alex").orElseThrow();
        assertEquals(alex, resolved);

        mutes.mutePlayer(resolved.id(), resolved.name(), Duration.ofHours(1), "toxic", "Mod").join();
        assertTrue(mutes.isMuted(alex.id()));

        Player online = players.join("Alex");
        mutes.onJoin(online);
        verify(online, atLeastOnce()).sendMessage(any(Component.class));
        verify(online, atLeastOnce()).sendActionBar(any(Component.class));
    }

    @Test
    void muteStoredByAnotherServerIsLoadedOnJoin() {
        Player bob = players.join("Bob");
        storage.saveMute(new VoiceMuteRecord(bob.getUniqueId(), "Bob", "network", "Mod", START,
                START.plus(Duration.ofMinutes(10)), true, "server-2"));
        NativeMuteService mutes = service();
        assertFalse(mutes.isMuted(bob.getUniqueId()));

        mutes.onJoin(bob);

        assertTrue(mutes.isVoiceBlocked(bob.getUniqueId()));
    }

    @Test
    void loadActiveMutesWarmsTheCacheAndNameLookup() {
        UUID id = UUID.randomUUID();
        storage.saveMute(new VoiceMuteRecord(id, "Ghost", "r", "Mod", START, null, true, "server-1"));
        NativeMuteService mutes = service();
        assertEquals(1, mutes.loadActiveMutes().join());
        assertTrue(mutes.isMuted(id));
        assertEquals(id, mutes.resolveTarget("ghost").orElseThrow().id());
    }

    @Test
    void bedrockPrefixAndUuidResolveOfflinePlayers() {
        KnownPlayer bedrock = players.addOffline(".PocketSteve");
        NativeMuteService mutes = service();
        assertEquals(bedrock, mutes.resolveTarget("PocketSteve").orElseThrow());
        assertEquals(bedrock, mutes.resolveTarget(".PocketSteve").orElseThrow());
        assertEquals(bedrock.id(), mutes.resolveTarget(bedrock.id().toString()).orElseThrow().id());
        assertEquals(bedrock.id(), mutes.resolveTarget(bedrock.id().toString().replace("-", "")).orElseThrow().id());

        KnownPlayer java = players.addOffline("JavaAlex");
        assertEquals(java, mutes.resolveTarget(".JavaAlex").orElseThrow());

        Player online = players.join(".TabletTom");
        assertEquals(online.getUniqueId(), mutes.resolveTarget("TabletTom").orElseThrow().id());
        assertTrue(mutes.resolveTarget("Nobody").isEmpty());
    }

    @Test
    void unmutingAnOfflinePlayerDeactivatesStoredMute() {
        KnownPlayer alex = players.addOffline("Alex");
        NativeMuteService mutes = service();
        mutes.mutePlayer(alex.id(), "Alex", Duration.ofHours(1), "r", "Mod").join();

        assertTrue(mutes.unmutePlayer(alex.id(), "Mod").join());

        assertFalse(mutes.isMuted(alex.id()));
        assertTrue(storage.findActiveMute(alex.id(), START).isEmpty());
        assertEquals(1, unmuteEvents(false));
        assertFalse(mutes.unmutePlayer(alex.id(), "Mod").join());
    }

    @Test
    void expirySweepFiresExactlyOneExpiredUnmuteEvenIfAnUnmuteRaces() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service();
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();

        clock.advance(Duration.ofMinutes(5));
        assertFalse(mutes.isMuted(steve.getUniqueId()));
        mutes.sweepExpired();
        mutes.sweepExpired();
        mutes.unmutePlayer(steve.getUniqueId(), "Mod").join();

        assertEquals(1, unmuteEvents(true));
        assertEquals(0, unmuteEvents(false));
        assertTrue(storage.findActiveMute(steve.getUniqueId(), clock.instant()).isEmpty());
        assertTrue(mutes.getActiveMutes().isEmpty());
    }

    @Test
    void sweepRunsOnAStartedAsyncTimer() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service();
        mutes.start();
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofSeconds(30), "r", "Mod").join();
        clock.advance(Duration.ofSeconds(31));
        scheduler.runPending();
        assertEquals(1, unmuteEvents(true));
        mutes.stop();
        assertTrue(scheduler.pending().isEmpty());
    }

    @Test
    void speakAttemptNoticeHasAThirtySecondCooldown() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service();
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        int before = scheduler.entityTasksRun();

        mutes.onSpeakAttempt(steve.getUniqueId());
        mutes.onSpeakAttempt(steve.getUniqueId());
        clock.advance(Duration.ofSeconds(29));
        mutes.onSpeakAttempt(steve.getUniqueId());
        assertEquals(before + 1, scheduler.entityTasksRun());

        clock.advance(Duration.ofSeconds(1));
        mutes.onSpeakAttempt(steve.getUniqueId());
        assertEquals(before + 2, scheduler.entityTasksRun());
    }

    @Test
    void speakAttemptIsSilentWhenNotifyIsOff() {
        Player steve = players.join("Steve");
        MutesConfig quiet = new MutesConfig(MutesConfig.Enforcement.NATIVE, false,
                new MutesConfig.Block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), MutesConfig.Indicator.NONE, false, 30);
        NativeMuteService mutes = service(quiet, mirror);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        int before = scheduler.entityTasksRun();
        mutes.onSpeakAttempt(steve.getUniqueId());
        assertEquals(before, scheduler.entityTasksRun());
    }

    @Test
    void bossBarIsShownRefreshedAndHiddenOnUnmute() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.BOSS_BAR), mirror);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        verify(steve, times(1)).showBossBar(any(BossBar.class));

        mutes.refreshIndicators();
        verify(steve, times(2)).showBossBar(any(BossBar.class));

        mutes.unmutePlayer(steve.getUniqueId(), "Mod").join();
        verify(steve).hideBossBar(any(BossBar.class));
    }

    @Test
    void bossBarIsHiddenWhenTheMuteExpires() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.BOSS_BAR), mirror);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(1), "r", "Mod").join();
        clock.advance(Duration.ofMinutes(2));
        mutes.sweepExpired();
        verify(steve).hideBossBar(any(BossBar.class));
    }

    @Test
    void actionBarRefreshesOnlyForOnlineMutedPlayers() {
        Player steve = players.join("Steve");
        Player quiet = players.join("Quiet");
        NativeMuteService mutes = service();
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        mutes.refreshIndicators();
        verify(steve, times(2)).sendActionBar(any(Component.class));
        verify(quiet, never()).sendActionBar(any(Component.class));
    }

    @Test
    void retiredPlayerEntitySchedulerIsSkipped() {
        Player steve = players.join("Steve");
        scheduler.retire(steve);
        NativeMuteService mutes = service();
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        verify(steve, never()).sendMessage(any(Component.class));
        assertTrue(mutes.isMuted(steve.getUniqueId()));
    }

    @Test
    void luckPermsEnforcementWithoutLuckPermsFallsBackToNativeBlocking() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.LUCKPERMS, false, MutesConfig.Indicator.NONE), MuteMirror.NONE);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        assertTrue(mutes.isVoiceBlocked(steve.getUniqueId()));
    }

    @Test
    void luckPermsEnforcementMirrorsInsteadOfBlockingPackets() {
        Player steve = players.join("Steve");
        RecordingMirror luckPerms = new RecordingMirror(true);
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.LUCKPERMS, false, MutesConfig.Indicator.NONE), luckPerms);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        assertTrue(mutes.isMuted(steve.getUniqueId()));
        assertFalse(mutes.isVoiceBlocked(steve.getUniqueId()));
        assertEquals(List.of("apply server-1 " + steve.getUniqueId() + " " + START.plus(Duration.ofMinutes(5)) + " [SVC]"), luckPerms.calls);

        clock.advance(Duration.ofMinutes(6));
        mutes.sweepExpired();
        assertEquals("remove " + steve.getUniqueId(), luckPerms.calls.get(1));
    }

    @Test
    void nativeWithMirrorBlocksAndMirrors() {
        Player steve = players.join("Steve");
        RecordingMirror luckPerms = new RecordingMirror(true);
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, true, MutesConfig.Indicator.NONE), luckPerms);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", null, "r", "Mod").join();
        assertTrue(mutes.isVoiceBlocked(steve.getUniqueId()));
        assertEquals(List.of("apply server-1 " + steve.getUniqueId() + " null [SVC]"), luckPerms.calls);
        mutes.unmutePlayer(steve.getUniqueId(), "Mod").join();
        assertEquals("remove " + steve.getUniqueId(), luckPerms.calls.get(1));
    }

    @Test
    void togglingEnforcementOrMirroringOnReloadReconcilesActiveMutes() {
        Player steve = players.join("Steve");
        RecordingMirror luckPerms = new RecordingMirror(true);
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.NONE), luckPerms);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(30), "r", "Mod").join();
        assertTrue(luckPerms.calls.isEmpty());

        mutes.updateConfig(config(MutesConfig.Enforcement.LUCKPERMS, false, MutesConfig.Indicator.NONE));
        assertFalse(mutes.isVoiceBlocked(steve.getUniqueId()));
        assertEquals(List.of("apply server-1 " + steve.getUniqueId() + " " + START.plus(Duration.ofMinutes(30)) + " [SVC]"), luckPerms.calls);

        mutes.updateMirrorTargets(Set.of(MuteMirror.Target.PLASMOVOICE));
        assertEquals("apply server-1 " + steve.getUniqueId() + " " + START.plus(Duration.ofMinutes(30)) + " [PLASMOVOICE]",
                luckPerms.calls.get(1));

        mutes.updateConfig(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.NONE));
        assertTrue(mutes.isVoiceBlocked(steve.getUniqueId()));
        assertEquals("removeServer server-1 " + steve.getUniqueId(), luckPerms.calls.get(2));
    }

    @Test
    void loadActiveMutesReconcilesWithLuckPermsWhenMirroringEnabledAndCleansUpWhenDisabled() {
        UUID id = UUID.randomUUID();
        storage.saveMute(new VoiceMuteRecord(id, "Ghost", "r", "Mod", START, null, true, "server-1"));
        RecordingMirror luckPerms = new RecordingMirror(true);
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.LUCKPERMS, false, MutesConfig.Indicator.NONE), luckPerms);
        mutes.updateMirrorTargets(Set.of(MuteMirror.Target.PLASMOVOICE));

        assertEquals(1, mutes.loadActiveMutes().join());
        assertEquals(List.of("apply server-1 " + id + " null [PLASMOVOICE]"), luckPerms.calls);

        RecordingMirror afterRestartMirror = new RecordingMirror(true);
        NativeMuteService afterRestartNative = service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.NONE), afterRestartMirror);
        assertEquals(1, afterRestartNative.loadActiveMutes().join());
        assertEquals(List.of("removeServer server-1 " + id), afterRestartMirror.calls);

        afterRestartNative.unmutePlayer(id, "Admin").join();
        assertEquals("remove " + id, afterRestartMirror.calls.get(1));
    }

    @Test
    void reloadReconciliationRefreshesFromSharedStorageInsteadOfResurrectingPardonedMute() {
        Player steve = players.join("Steve");
        RecordingMirror luckPerms = new RecordingMirror(true);
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.NONE), luckPerms);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", null, "local perm", "Admin").join();

        storage.deactivateActiveMutes(steve.getUniqueId());
        mutes.updateConfig(config(MutesConfig.Enforcement.LUCKPERMS, false, MutesConfig.Indicator.NONE));

        assertFalse(mutes.isMuted(steve.getUniqueId()));
        assertTrue(luckPerms.calls.isEmpty(), luckPerms.calls.toString());
    }

    @Test
    void luckPermsPendingFallbackAndFailureKeepNativeBlockingActive() {
        Player steve = players.join("Steve");
        CompletableFuture<MuteMirror.Outcome> pending = new CompletableFuture<>();
        MuteMirror delayedMirror = new MuteMirror() {
            @Override
            public CompletableFuture<Outcome> applyAsync(UUID playerId, String ownerId, @Nullable Instant expiresAt, Set<Target> targets) {
                return pending;
            }

            @Override
            public CompletableFuture<Void> removeAsync(UUID playerId) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletableFuture<Void> removeOwnedByServerAsync(UUID playerId, String ownerId) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public boolean isAvailable() {
                return true;
            }
        };
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.LUCKPERMS, false, MutesConfig.Indicator.NONE), delayedMirror);
        CompletableFuture<VoiceMuteRecord> muteFuture = mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod");
        assertTrue(mutes.isVoiceBlocked(steve.getUniqueId()));

        pending.complete(MuteMirror.Outcome.FALLBACK_NATIVE);
        muteFuture.join();
        assertTrue(mutes.isVoiceBlocked(steve.getUniqueId()));

        RecordingMirror failing = new RecordingMirror(true);
        failing.failNextApply = true;
        NativeMuteService mutes2 = service(config(MutesConfig.Enforcement.LUCKPERMS, false, MutesConfig.Indicator.NONE), failing);
        mutes2.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        assertTrue(mutes2.isVoiceBlocked(steve.getUniqueId()));
    }

    @Test
    void queuedAutomaticMuteDoesNotSurviveLaterPardonOrManualMute() {
        Player steve = players.join("Steve");
        ManualScheduler deferred = new ManualScheduler().deferAsync();
        NativeMuteService mutes = new NativeMuteService(
                config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.NONE),
                storage, deferred, players, TestMessages.renderer(), events::add, MuteMirror.NONE,
                new StrikeCountCache((id, since) -> 0, Runnable::run, clock, Duration.ofMinutes(10), Duration.ofSeconds(30)),
                id -> true, clock, "server-1", Logger.getLogger("test"));

        CompletableFuture<VoiceMuteRecord> autoFuture = mutes.mutePlayer(
                steve.getUniqueId(), "Steve", Duration.ofMinutes(15), "auto", "VoiceWarden", true, "severe");
        CompletableFuture<Boolean> pardonFuture = mutes.pardonPlayer(steve.getUniqueId(), "Admin");
        while (!deferred.pending().isEmpty()) {
            deferred.runPending();
        }

        assertNull(autoFuture.join());
        pardonFuture.join();
        assertFalse(mutes.isMuted(steve.getUniqueId()));
        assertTrue(storage.findActiveMute(steve.getUniqueId(), clock.instant()).isEmpty());

        CompletableFuture<VoiceMuteRecord> auto2 = mutes.mutePlayer(
                steve.getUniqueId(), "Steve", Duration.ofMinutes(30), "auto", "VoiceWarden", true, "severe");
        CompletableFuture<VoiceMuteRecord> manual = mutes.mutePlayer(
                steve.getUniqueId(), "Steve", Duration.ofMinutes(2), "manual", "Admin");
        while (!deferred.pending().isEmpty()) {
            deferred.runPending();
        }

        assertNull(auto2.join());
        assertEquals(START.plus(Duration.ofMinutes(2)), manual.join().expiresAt());
        assertEquals(START.plus(Duration.ofMinutes(2)), mutes.getActiveMute(steve.getUniqueId()).orElseThrow().expiresAt());
    }

    @Test
    void fallbackUnavailableReadOnJoinDoesNotEvictCachedPermanentMute() {
        Player steve = players.join("Steve");
        VoiceMuteRecord perm = new VoiceMuteRecord(steve.getUniqueId(), "Steve", "perm", "Admin", START, null, true, "server-1");
        java.util.concurrent.atomic.AtomicBoolean primaryAvailable = new java.util.concurrent.atomic.AtomicBoolean(true);
        dev.voicewarden.core.storage.StorageProvider flaky = (dev.voicewarden.core.storage.StorageProvider) java.lang.reflect.Proxy.newProxyInstance(
                dev.voicewarden.core.storage.StorageProvider.class.getClassLoader(),
                new Class<?>[] {dev.voicewarden.core.storage.StorageProvider.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("isAvailable")) {
                        return primaryAvailable.get();
                    }
                    if (!primaryAvailable.get() && method.getName().equals("findActiveMute")) {
                        return java.util.Optional.empty();
                    }
                    return method.invoke(storage, args);
                });
        storage.saveMute(perm);
        NativeMuteService mutes = new NativeMuteService(
                config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.NONE),
                flaky, scheduler, players, TestMessages.renderer(), events::add, MuteMirror.NONE,
                new StrikeCountCache((id, since) -> 0, Runnable::run, clock, Duration.ofMinutes(10), Duration.ofSeconds(30)),
                id -> true, clock, "server-1", Logger.getLogger("test"));
        assertEquals(1, mutes.loadActiveMutes().join());
        assertTrue(mutes.isMuted(steve.getUniqueId()));

        primaryAvailable.set(false);
        mutes.onJoin(steve);

        assertTrue(mutes.isMuted(steve.getUniqueId()));
        assertTrue(mutes.getActiveMute(steve.getUniqueId()).orElseThrow().isPermanent());
    }

    @Test
    void sharedDbExpiryDoesNotDeactivateNewerLongerMuteFromAnotherServer() {
        Player steve = players.join("Steve");
        RecordingMirror luckPerms = new RecordingMirror(true);
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, true, MutesConfig.Indicator.NONE), luckPerms);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "short", "Mod").join();
        luckPerms.calls.clear();

        VoiceMuteRecord serverBMute = new VoiceMuteRecord(
                steve.getUniqueId(), "Steve", "extended on server B", "Admin",
                START.plus(Duration.ofMinutes(2)), START.plus(Duration.ofHours(1)), true, "server-2");
        storage.deactivateActiveMutes(steve.getUniqueId());
        storage.saveMute(serverBMute);

        clock.advance(Duration.ofMinutes(5));
        mutes.sweepExpired();

        assertEquals(serverBMute, storage.findActiveMute(steve.getUniqueId(), clock.instant()).orElseThrow());
        assertEquals(serverBMute, mutes.getActiveMute(steve.getUniqueId()).orElseThrow());
        assertEquals(0, unmuteEvents(true));
        assertTrue(luckPerms.calls.isEmpty(), luckPerms.calls.toString());
    }

    @Test
    void onJoinRefreshesStaleLocalCacheFromSharedStorage() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.BOSS_BAR), mirror);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofHours(1), "local", "Mod").join();
        assertTrue(mutes.isMuted(steve.getUniqueId()));

        storage.deactivateActiveMutes(steve.getUniqueId());
        mutes.onJoin(steve);

        assertFalse(mutes.isMuted(steve.getUniqueId()));
        verify(steve).hideBossBar(any(BossBar.class));

        VoiceMuteRecord permOnServerB = new VoiceMuteRecord(
                steve.getUniqueId(), "Steve", "perm", "Admin", START, null, true, "server-2");
        storage.saveMute(permOnServerB);
        mutes.onJoin(steve);
        assertTrue(mutes.getActiveMute(steve.getUniqueId()).orElseThrow().isPermanent());
    }

    @Test
    void automaticMuteDoesNotShortenOrOverwriteStrongerStaffMute() {
        Player steve = players.join("Steve");
        RecordingMirror luckPerms = new RecordingMirror(true);
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, true, MutesConfig.Indicator.NONE), luckPerms);

        VoiceMuteRecord staffPerm = mutes.mutePlayer(steve.getUniqueId(), "Steve", null, "staff perm", "Admin").join();
        luckPerms.calls.clear();
        events.clear();

        VoiceMuteRecord autoShort = mutes.mutePlayer(
                steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "auto", "VoiceWarden", true, "severe").join();
        assertNull(autoShort);
        assertEquals(staffPerm, mutes.getActiveMute(steve.getUniqueId()).orElseThrow());
        assertEquals(staffPerm, storage.findActiveMute(steve.getUniqueId(), clock.instant()).orElseThrow());
        assertTrue(events.isEmpty());
        assertTrue(luckPerms.calls.isEmpty());

        mutes.unmutePlayer(steve.getUniqueId(), "Admin").join();
        VoiceMuteRecord staffShort = mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "short", "Admin").join();
        assertEquals(staffShort, mutes.getActiveMute(steve.getUniqueId()).orElseThrow());

        VoiceMuteRecord autoLonger = mutes.mutePlayer(
                steve.getUniqueId(), "Steve", Duration.ofMinutes(30), "severe", "VoiceWarden", true, "severe").join();
        assertEquals(START.plus(Duration.ofMinutes(30)), autoLonger.expiresAt());
        assertEquals(autoLonger, mutes.getActiveMute(steve.getUniqueId()).orElseThrow());
    }

    @Test
    void automaticMuteRespectsStrongerMuteStoredByAnotherServer() {
        Player steve = players.join("Steve");
        VoiceMuteRecord serverBPerm = new VoiceMuteRecord(
                steve.getUniqueId(), "Steve", "network perm", "Admin", START, null, true, "server-2");
        storage.saveMute(serverBPerm);
        NativeMuteService mutes = service();

        VoiceMuteRecord auto = mutes.mutePlayer(
                steve.getUniqueId(), "Steve", Duration.ofMinutes(10), "auto", "VoiceWarden", true, "severe").join();
        assertNull(auto);
        assertEquals(serverBPerm, storage.findActiveMute(steve.getUniqueId(), clock.instant()).orElseThrow());
        assertEquals(serverBPerm, mutes.getActiveMute(steve.getUniqueId()).orElseThrow());
    }

    @Test
    void pardonClearsMuteAndStrikes() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service();
        storage.recordStrike(dev.voicewarden.core.storage.StrikeRecord.unsaved(steve.getUniqueId(), "Steve",
                dev.voicewarden.api.FlagSeverity.MILD, "x", "x", START, "server-1"));
        assertEquals(1, mutes.getActiveStrikes(steve.getUniqueId()));
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();

        assertTrue(mutes.pardonPlayer(steve.getUniqueId(), "Mod").join());

        assertFalse(mutes.isMuted(steve.getUniqueId()));
        assertEquals(0, mutes.getActiveStrikes(steve.getUniqueId()));
    }

    @Test
    void muteAndUnmuteEventsDispatchOffThreadViaScheduler() {
        ManualScheduler deferred = new ManualScheduler().deferAsync();
        List<Event> fired = new ArrayList<>();
        NativeMuteService mutes = new NativeMuteService(
                config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.NONE),
                storage, deferred, players, TestMessages.renderer(), fired::add, MuteMirror.NONE,
                new StrikeCountCache((id, since) -> 0, Runnable::run, clock, Duration.ofMinutes(10), Duration.ofSeconds(30)),
                id -> true, clock, "server-1", Logger.getLogger("test"));
        mutes.mutePlayer(UUID.randomUUID(), "x", Duration.ofMinutes(5), "r", "Mod");
        assertTrue(fired.isEmpty());
        deferred.runPending();
        assertEquals(1, fired.size());
        assertTrue(fired.get(0).isAsynchronous());
    }

    @Test
    void stopClearsActiveBossBarsForOnlinePlayers() {
        Player steve = players.join("Steve");
        NativeMuteService mutes = service(config(MutesConfig.Enforcement.NATIVE, false, MutesConfig.Indicator.BOSS_BAR), mirror);
        mutes.mutePlayer(steve.getUniqueId(), "Steve", Duration.ofMinutes(5), "r", "Mod").join();
        mutes.stop();
        verify(steve).hideBossBar(any(BossBar.class));
    }

    @Test
    void strikeCountCacheStaleRefreshDoesNotOverwriteNewerPutOrForget() {
        UUID player = UUID.randomUUID();
        List<Runnable> queued = new ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger dbValue = new java.util.concurrent.atomic.AtomicInteger(1);
        StrikeCountCache cache = new StrikeCountCache(
                (id, since) -> dbValue.get(), queued::add, clock, Duration.ofMinutes(10), Duration.ofSeconds(30));

        cache.refresh(player);
        assertEquals(1, queued.size());
        cache.put(player, 5);
        queued.removeFirst().run();
        assertEquals(5, cache.count(player));

        dbValue.set(2);
        cache.invalidate(player);
        assertEquals(1, queued.size());
        dbValue.set(9);
        cache.invalidate(player);
        queued.removeFirst().run();
        assertEquals(1, queued.size());
        queued.removeFirst().run();
        assertEquals(9, cache.count(player));

        cache.refresh(player);
        cache.forget(player);
        while (!queued.isEmpty()) {
            queued.removeFirst().run();
        }
        assertEquals(0, cache.count(player));
    }

    @Test
    void strikeCountCacheLoadDoesNotOverwriteConcurrentPutForgetOrWindowChange() throws Exception {
        UUID pPut = UUID.randomUUID();
        UUID pForget = UUID.randomUUID();
        UUID pWindow = UUID.randomUUID();
        java.util.concurrent.CountDownLatch inLoader = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseLoader = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch> entered = new java.util.concurrent.atomic.AtomicReference<>(inLoader);
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch> release = new java.util.concurrent.atomic.AtomicReference<>(releaseLoader);
        java.util.concurrent.atomic.AtomicInteger dbValue = new java.util.concurrent.atomic.AtomicInteger(3);
        List<Runnable> queued = new ArrayList<>();
        StrikeCountCache cache = new StrikeCountCache((id, since) -> {
            entered.get().countDown();
            try {
                assertTrue(release.get().await(5, java.util.concurrent.TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return dbValue.get();
        }, queued::add, clock, Duration.ofMinutes(10), Duration.ofSeconds(30));

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<Integer> loadPut = pool.submit(() -> cache.load(pPut));
            assertTrue(inLoader.await(5, java.util.concurrent.TimeUnit.SECONDS));
            cache.put(pPut, 0);
            releaseLoader.countDown();
            assertEquals(3, loadPut.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, cache.count(pPut), "in-flight load must not overwrite concurrent put()");

            java.util.concurrent.CountDownLatch entered2 = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch release2 = new java.util.concurrent.CountDownLatch(1);
            entered.set(entered2);
            release.set(release2);
            dbValue.set(4);
            java.util.concurrent.Future<Integer> loadForget = pool.submit(() -> cache.load(pForget));
            assertTrue(entered2.await(5, java.util.concurrent.TimeUnit.SECONDS));
            cache.forget(pForget);
            release2.countDown();
            assertEquals(4, loadForget.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, cache.count(pForget), "in-flight load must not resurrect a forgotten slot");

            java.util.concurrent.CountDownLatch entered3 = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch release3 = new java.util.concurrent.CountDownLatch(1);
            entered.set(entered3);
            release.set(release3);
            dbValue.set(7);
            java.util.concurrent.Future<Integer> loadWindow = pool.submit(() -> cache.load(pWindow));
            assertTrue(entered3.await(5, java.util.concurrent.TimeUnit.SECONDS));
            cache.setWindow(Duration.ofMinutes(20));
            release3.countDown();
            assertEquals(7, loadWindow.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, cache.count(pWindow), "in-flight load must not populate cache after setWindow()");
        } finally {
            release.get().countDown();
            pool.shutdownNow();
        }
    }

    static final class RecordingMirror implements MuteMirror {
        final List<String> calls = new ArrayList<>();
        private final boolean available;
        boolean failNextApply;
        Outcome nextOutcome = Outcome.ENFORCED;

        RecordingMirror(boolean available) {
            this.available = available;
        }

        @Override
        public CompletableFuture<Outcome> applyAsync(UUID playerId, String ownerId, @Nullable Instant expiresAt, Set<Target> targets) {
            calls.add("apply " + ownerId + " " + playerId + " " + expiresAt + " " + targets.stream().map(Enum::name).sorted().toList());
            if (failNextApply) {
                failNextApply = false;
                return CompletableFuture.failedFuture(new IllegalStateException("lp unavailable"));
            }
            return CompletableFuture.completedFuture(nextOutcome);
        }

        @Override
        public CompletableFuture<Void> removeAsync(UUID playerId) {
            calls.add("remove " + playerId);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> removeOwnedByServerAsync(UUID playerId, String ownerId) {
            calls.add("removeServer " + ownerId + " " + playerId);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean isAvailable() {
            return available;
        }
    }
}
