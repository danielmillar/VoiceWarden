package dev.voicewarden.core.audio;

import dev.voicewarden.core.ipc.IpcMessage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class AudioTagMonitor {

    private record MusicSlice(Instant at, int durationMs, float score) {
    }

    private record SfxHit(Instant at, String tag, float score) {
    }

    private final Map<UUID, Deque<MusicSlice>> musicSlices = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> musicCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<SfxHit>> sfxHits = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> sfxCooldowns = new ConcurrentHashMap<>();
    private volatile MusicSpamConfig config;
    private volatile Set<String> normalizedSfxTags;

    public AudioTagMonitor(MusicSpamConfig config) {
        updateConfig(config);
    }

    public void updateConfig(MusicSpamConfig newConfig) {
        this.config = Objects.requireNonNull(newConfig, "newConfig");
        Set<String> normalized = new HashSet<>();
        for (String tag : newConfig.soundEffects().tags()) {
            String trimmed = tag.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                normalized.add(trimmed);
            }
        }
        this.normalizedSfxTags = Set.copyOf(normalized);
    }

    public List<AcousticAbuseEvent> record(IpcMessage.AudioTagResult result, short[] pcm16k, Instant now) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(now, "now");
        MusicSpamConfig current = config;
        short[] audio = pcm16k == null ? new short[0] : pcm16k;
        List<AcousticAbuseEvent> events = new ArrayList<>(2);
        evaluateMusic(result, audio, now, current, events);
        evaluateSoundEffect(result, audio, now, current.soundEffects(), events);
        return events;
    }

    public void clearPlayer(UUID playerId) {
        musicSlices.remove(playerId);
        musicCooldowns.remove(playerId);
        sfxHits.remove(playerId);
        sfxCooldowns.remove(playerId);
    }

    public void sweep(Instant now) {
        MusicSpamConfig current = config;
        Instant musicCutoff = now.minusSeconds(current.detectionWindowSeconds());
        pruneMap(musicSlices, musicCutoff);
        Instant musicCooldownCutoff = now.minus(current.cooldown());
        musicCooldowns.values().removeIf(last -> !last.isAfter(musicCooldownCutoff));

        MusicSpamConfig.SoundEffects sfx = current.soundEffects();
        Instant sfxCutoff = now.minusSeconds(sfx.windowSeconds());
        pruneSfxMap(sfxHits, sfxCutoff);
        Instant sfxCooldownCutoff = now.minus(sfx.cooldown());
        sfxCooldowns.values().removeIf(last -> !last.isAfter(sfxCooldownCutoff));
    }

    public void clearAll() {
        musicSlices.clear();
        musicCooldowns.clear();
        sfxHits.clear();
        sfxCooldowns.clear();
    }

    private void evaluateMusic(
            IpcMessage.AudioTagResult result,
            short[] pcm,
            Instant now,
            MusicSpamConfig current,
            List<AcousticAbuseEvent> events) {
        if (!current.enabled() || result.durationMs() <= 0) {
            return;
        }
        if (result.musicScore() < current.threshold() || result.musicScore() <= result.speechScore()) {
            return;
        }
        UUID playerId = result.playerId();
        if (isCoolingDown(musicCooldowns, playerId, now, current.cooldown())) {
            return;
        }
        Instant cutoff = now.minusSeconds(current.detectionWindowSeconds());
        AcousticAbuseEvent[] triggered = new AcousticAbuseEvent[1];
        musicSlices.compute(playerId, (id, existing) -> {
            Deque<MusicSlice> slices = existing != null ? existing : new ArrayDeque<>();
            while (!slices.isEmpty() && slices.peekFirst().at().isBefore(cutoff)) {
                slices.pollFirst();
            }
            slices.addLast(new MusicSlice(now, result.durationMs(), result.musicScore()));
            int totalMs = 0;
            float peakScore = 0f;
            for (MusicSlice slice : slices) {
                totalMs += slice.durationMs();
                peakScore = Math.max(peakScore, slice.score());
            }
            if (totalMs >= current.minDurationSeconds() * 1000 && !isCoolingDown(musicCooldowns, playerId, now, current.cooldown())) {
                int count = slices.size();
                slices.clear();
                musicCooldowns.put(playerId, now);
                triggered[0] = new AcousticAbuseEvent(
                        playerId,
                        AcousticAbuseEvent.Kind.MUSIC,
                        peakRms(pcm),
                        0.0,
                        totalMs,
                        pcm,
                        count,
                        peakScore,
                        "Music");
                return null;
            }
            return slices;
        });
        if (triggered[0] != null) {
            events.add(triggered[0]);
        }
    }

    private void evaluateSoundEffect(
            IpcMessage.AudioTagResult result,
            short[] pcm,
            Instant now,
            MusicSpamConfig.SoundEffects sfx,
            List<AcousticAbuseEvent> events) {
        Set<String> targets = normalizedSfxTags;
        if (!sfx.enabled() || targets.isEmpty()) {
            return;
        }
        IpcMessage.AudioTag bestMatch = null;
        for (IpcMessage.AudioTag tag : result.topTags()) {
            if (tag.score() >= sfx.threshold()
                    && tag.score() > result.speechScore()
                    && targets.contains(tag.name().trim().toLowerCase(Locale.ROOT))) {
                if (bestMatch == null || tag.score() > bestMatch.score()) {
                    bestMatch = tag;
                }
            }
        }
        if (bestMatch == null) {
            return;
        }
        UUID playerId = result.playerId();
        if (isCoolingDown(sfxCooldowns, playerId, now, sfx.cooldown())) {
            return;
        }
        IpcMessage.AudioTag matched = bestMatch;
        Instant cutoff = now.minusSeconds(sfx.windowSeconds());
        AcousticAbuseEvent[] triggered = new AcousticAbuseEvent[1];
        sfxHits.compute(playerId, (id, existing) -> {
            Deque<SfxHit> hits = existing != null ? existing : new ArrayDeque<>();
            while (!hits.isEmpty() && hits.peekFirst().at().isBefore(cutoff)) {
                hits.pollFirst();
            }
            hits.addLast(new SfxHit(now, matched.name(), matched.score()));
            if (hits.size() >= sfx.repeatCount() && !isCoolingDown(sfxCooldowns, playerId, now, sfx.cooldown())) {
                int count = hits.size();
                float peakScore = 0f;
                for (SfxHit hit : hits) {
                    peakScore = Math.max(peakScore, hit.score());
                }
                hits.clear();
                sfxCooldowns.put(playerId, now);
                triggered[0] = new AcousticAbuseEvent(
                        playerId,
                        AcousticAbuseEvent.Kind.SOUND_EFFECT,
                        peakRms(pcm),
                        0.0,
                        result.durationMs(),
                        pcm,
                        count,
                        peakScore,
                        matched.name());
                return null;
            }
            return hits;
        });
        if (triggered[0] != null) {
            events.add(triggered[0]);
        }
    }

    private static boolean isCoolingDown(Map<UUID, Instant> cooldowns, UUID playerId, Instant now, Duration cooldown) {
        if (cooldown.isZero() || cooldown.isNegative()) {
            return false;
        }
        Instant last = cooldowns.get(playerId);
        return last != null && now.isBefore(last.plus(cooldown));
    }

    private static void pruneMap(Map<UUID, Deque<MusicSlice>> map, Instant cutoff) {
        map.forEach((id, ignored) -> map.computeIfPresent(id, (key, deque) -> {
            while (!deque.isEmpty() && deque.peekFirst().at().isBefore(cutoff)) {
                deque.pollFirst();
            }
            return deque.isEmpty() ? null : deque;
        }));
    }

    private static void pruneSfxMap(Map<UUID, Deque<SfxHit>> map, Instant cutoff) {
        map.forEach((id, ignored) -> map.computeIfPresent(id, (key, deque) -> {
            while (!deque.isEmpty() && deque.peekFirst().at().isBefore(cutoff)) {
                deque.pollFirst();
            }
            return deque.isEmpty() ? null : deque;
        }));
    }

    private static double peakRms(short[] pcm) {
        if (pcm.length == 0) {
            return 0.0;
        }
        int block = AcousticAbuseDetector.BLOCK_SAMPLES;
        double peak = 0;
        for (int pos = 0; pos < pcm.length; pos += block) {
            int end = Math.min(pcm.length, pos + block);
            long sumSq = 0;
            for (int i = pos; i < end; i++) {
                int s = pcm[i];
                sumSq += (long) s * s;
            }
            peak = Math.max(peak, Math.sqrt((double) sumSq / (end - pos)));
        }
        return peak;
    }
}
