package dev.voicewarden.core.audio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class SoundboardRepeatDetector {

    public static final int MAX_HISTORY_CLIPS = 24;
    private static final long NEVER = Long.MIN_VALUE;

    private record Clip(long timestampMs, AudioFingerprint fingerprint) {
    }

    private final UUID playerId;
    private final List<Clip> history = new ArrayList<>();
    private SoundboardSpamConfig config;
    private long lastTriggerMs = NEVER;

    public SoundboardRepeatDetector(UUID playerId, SoundboardSpamConfig config) {
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        reconfigure(config);
    }

    public void reconfigure(SoundboardSpamConfig newConfig) {
        config = Objects.requireNonNull(newConfig, "newConfig");
        if (!config.enabled()) {
            history.clear();
        }
    }

    public Optional<AcousticAbuseEvent> processClip(short[] pcm16k, long nowMs) {
        if (!config.enabled() || pcm16k == null || pcm16k.length == 0) {
            return Optional.empty();
        }
        Optional<AudioFingerprint> computed = AudioFingerprint.compute(pcm16k, config.minClipMs());
        if (computed.isEmpty()) {
            return Optional.empty();
        }
        AudioFingerprint current = computed.get();
        long cutoff = nowMs - config.windowSeconds() * 1000L;
        history.removeIf(clip -> clip.timestampMs() < cutoff);

        List<Clip> matched = new ArrayList<>();
        double bestSimilarity = 0.0;
        double sumSimilarity = 0.0;
        for (Clip previous : history) {
            double sim = current.similarity(previous.fingerprint());
            if (sim >= config.similarityThreshold()) {
                matched.add(previous);
                bestSimilarity = Math.max(bestSimilarity, sim);
                sumSimilarity += sim;
            }
        }

        history.add(new Clip(nowMs, current));
        while (history.size() > MAX_HISTORY_CLIPS) {
            history.removeFirst();
        }

        int totalPlays = matched.size() + 1;
        if (totalPlays < config.repeatCount() || coolingDown(nowMs)) {
            return Optional.empty();
        }

        Iterator<Clip> it = history.iterator();
        while (it.hasNext()) {
            Clip entry = it.next();
            if (entry.fingerprint() == current || matched.contains(entry)) {
                it.remove();
            }
        }
        lastTriggerMs = nowMs;

        double avgSimilarity = matched.isEmpty() ? bestSimilarity : sumSimilarity / matched.size();
        short[] clipCopy = pcm16k.length > AudioFingerprint.MAX_SAMPLES
                ? Arrays.copyOf(pcm16k, AudioFingerprint.MAX_SAMPLES)
                : pcm16k.clone();
        return Optional.of(new AcousticAbuseEvent(
                playerId,
                AcousticAbuseEvent.Kind.SOUNDBOARD_REPEAT,
                peakRms(clipCopy),
                0.0,
                current.activeDurationMs(),
                clipCopy,
                totalPlays,
                avgSimilarity,
                totalPlays + "x in " + config.windowSeconds() + "s"));
    }

    public void clearHistory() {
        history.clear();
    }

    private boolean coolingDown(long nowMs) {
        return lastTriggerMs != NEVER && nowMs - lastTriggerMs < config.cooldownSeconds() * 1000L;
    }

    private static double peakRms(short[] pcm) {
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
