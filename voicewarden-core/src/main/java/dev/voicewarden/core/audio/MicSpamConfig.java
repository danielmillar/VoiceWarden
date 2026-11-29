package dev.voicewarden.core.audio;

import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.core.moderation.EscalationStep;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

public record MicSpamConfig(
        boolean enabled,
        int clippingSampleThreshold,
        double clippingRatio,
        double rmsThreshold,
        int minDurationMs,
        int cooldownSeconds,
        List<VoiceAction> escalation,
        List<EscalationStep> escalationSteps,
        int windowMinutes,
        Duration muteDuration,
        boolean notifyDiscord,
        int burstMinDurationMs,
        int burstCount,
        int burstWindowSeconds) {

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_CLIPPING_SAMPLE_THRESHOLD = 28_000;
    public static final double DEFAULT_CLIPPING_RATIO = 0.12;
    public static final double DEFAULT_RMS_THRESHOLD = 15_000.0;
    public static final int DEFAULT_MIN_DURATION_MS = 800;
    public static final int DEFAULT_COOLDOWN_SECONDS = 15;
    public static final List<VoiceAction> DEFAULT_ESCALATION = List.of(VoiceAction.WARN, VoiceAction.MUTE);
    public static final int DEFAULT_WINDOW_MINUTES = 5;
    public static final Duration DEFAULT_MUTE_DURATION = Duration.ofMinutes(5);
    public static final boolean DEFAULT_NOTIFY_DISCORD = true;
    public static final int DEFAULT_BURST_MIN_DURATION_MS = 250;
    public static final int DEFAULT_BURST_COUNT = 3;
    public static final int DEFAULT_BURST_WINDOW_SECONDS = 15;

    public static final int MIN_CLIPPING_SAMPLE_THRESHOLD = 1_000;
    public static final int MAX_CLIPPING_SAMPLE_THRESHOLD = 32_767;
    public static final double MIN_CLIPPING_RATIO = 0.01;
    public static final double MAX_CLIPPING_RATIO = 1.0;
    public static final double MIN_RMS_THRESHOLD = 1_000.0;
    public static final double MAX_RMS_THRESHOLD = 32_767.0;
    public static final int MIN_DURATION_MS = 100;
    public static final int MAX_DURATION_MS = 10_000;
    public static final int MAX_COOLDOWN_SECONDS = 3_600;
    public static final int MIN_WINDOW_MINUTES = 1;
    public static final int MAX_WINDOW_MINUTES = 1_440;
    public static final int MIN_BURST_DURATION_MS = 100;
    public static final int MAX_BURST_DURATION_MS = 2_000;
    public static final int MIN_BURST_COUNT = 2;
    public static final int MAX_BURST_COUNT = 20;
    public static final int MIN_BURST_WINDOW_SECONDS = 3;
    public static final int MAX_BURST_WINDOW_SECONDS = 120;

    public MicSpamConfig {
        clippingSampleThreshold = Math.max(MIN_CLIPPING_SAMPLE_THRESHOLD, Math.min(MAX_CLIPPING_SAMPLE_THRESHOLD, clippingSampleThreshold));
        clippingRatio = clamp(clippingRatio, MIN_CLIPPING_RATIO, MAX_CLIPPING_RATIO, DEFAULT_CLIPPING_RATIO);
        rmsThreshold = clamp(rmsThreshold, MIN_RMS_THRESHOLD, MAX_RMS_THRESHOLD, DEFAULT_RMS_THRESHOLD);
        minDurationMs = Math.max(MIN_DURATION_MS, Math.min(MAX_DURATION_MS, minDurationMs));
        cooldownSeconds = Math.max(0, Math.min(MAX_COOLDOWN_SECONDS, cooldownSeconds));
        if (escalationSteps != null && !escalationSteps.isEmpty()) {
            escalationSteps = List.copyOf(escalationSteps);
            escalation = escalationSteps.stream().map(EscalationStep::action).toList();
        } else {
            escalation = escalation == null || escalation.isEmpty() ? DEFAULT_ESCALATION : List.copyOf(escalation);
            escalationSteps = EscalationStep.fromActions(escalation);
        }
        windowMinutes = Math.max(MIN_WINDOW_MINUTES, Math.min(MAX_WINDOW_MINUTES, windowMinutes));
        Objects.requireNonNull(muteDuration, "muteDuration");
        if (!muteDuration.isPositive()) {
            muteDuration = DEFAULT_MUTE_DURATION;
        }
        burstMinDurationMs = Math.max(MIN_BURST_DURATION_MS, Math.min(MAX_BURST_DURATION_MS, burstMinDurationMs));
        burstCount = Math.max(MIN_BURST_COUNT, Math.min(MAX_BURST_COUNT, burstCount));
        burstWindowSeconds = Math.max(MIN_BURST_WINDOW_SECONDS, Math.min(MAX_BURST_WINDOW_SECONDS, burstWindowSeconds));
    }

    public MicSpamConfig(
            boolean enabled,
            int clippingSampleThreshold,
            double clippingRatio,
            double rmsThreshold,
            int minDurationMs,
            int cooldownSeconds,
            List<VoiceAction> escalation,
            int windowMinutes,
            Duration muteDuration,
            boolean notifyDiscord,
            int burstMinDurationMs,
            int burstCount,
            int burstWindowSeconds) {
        this(
                enabled,
                clippingSampleThreshold,
                clippingRatio,
                rmsThreshold,
                minDurationMs,
                cooldownSeconds,
                escalation,
                escalation == null || escalation.isEmpty()
                        ? EscalationStep.fromActions(DEFAULT_ESCALATION)
                        : EscalationStep.fromActions(escalation),
                windowMinutes,
                muteDuration,
                notifyDiscord,
                burstMinDurationMs,
                burstCount,
                burstWindowSeconds);
    }

    public MicSpamConfig(
            boolean enabled,
            int clippingSampleThreshold,
            double clippingRatio,
            double rmsThreshold,
            int minDurationMs,
            int cooldownSeconds,
            List<VoiceAction> escalation,
            int windowMinutes,
            Duration muteDuration,
            boolean notifyDiscord) {
        this(
                enabled,
                clippingSampleThreshold,
                clippingRatio,
                rmsThreshold,
                minDurationMs,
                cooldownSeconds,
                escalation,
                windowMinutes,
                muteDuration,
                notifyDiscord,
                DEFAULT_BURST_MIN_DURATION_MS,
                DEFAULT_BURST_COUNT,
                DEFAULT_BURST_WINDOW_SECONDS);
    }

    public static MicSpamConfig withSteps(
            boolean enabled,
            int clippingSampleThreshold,
            double clippingRatio,
            double rmsThreshold,
            int minDurationMs,
            int cooldownSeconds,
            List<EscalationStep> escalationSteps,
            int windowMinutes,
            Duration muteDuration,
            boolean notifyDiscord,
            int burstMinDurationMs,
            int burstCount,
            int burstWindowSeconds) {
        return new MicSpamConfig(
                enabled,
                clippingSampleThreshold,
                clippingRatio,
                rmsThreshold,
                minDurationMs,
                cooldownSeconds,
                DEFAULT_ESCALATION,
                escalationSteps,
                windowMinutes,
                muteDuration,
                notifyDiscord,
                burstMinDurationMs,
                burstCount,
                burstWindowSeconds);
    }

    public static MicSpamConfig defaults() {
        return new MicSpamConfig(
                DEFAULT_ENABLED,
                DEFAULT_CLIPPING_SAMPLE_THRESHOLD,
                DEFAULT_CLIPPING_RATIO,
                DEFAULT_RMS_THRESHOLD,
                DEFAULT_MIN_DURATION_MS,
                DEFAULT_COOLDOWN_SECONDS,
                DEFAULT_ESCALATION,
                DEFAULT_WINDOW_MINUTES,
                DEFAULT_MUTE_DURATION,
                DEFAULT_NOTIFY_DISCORD,
                DEFAULT_BURST_MIN_DURATION_MS,
                DEFAULT_BURST_COUNT,
                DEFAULT_BURST_WINDOW_SECONDS);
    }

    public VoiceAction action() {
        return escalation.getFirst();
    }

    public VoiceAction actionForHit(int hitNumber) {
        return stepForHit(hitNumber).action();
    }

    public EscalationStep stepForHit(int hitNumber) {
        int index = Math.min(Math.max(0, hitNumber - 1), escalationSteps.size() - 1);
        return escalationSteps.get(index);
    }

    public Duration cooldown() {
        return Duration.ofSeconds(cooldownSeconds);
    }

    public Duration window() {
        return Duration.ofMinutes(windowMinutes);
    }

    private static double clamp(double value, double min, double max, double fallback) {
        return Double.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback;
    }
}
