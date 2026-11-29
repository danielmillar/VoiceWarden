package dev.voicewarden.core.audio;

import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.core.moderation.EscalationStep;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

public record SoundboardSpamConfig(
        boolean enabled,
        int repeatCount,
        int windowSeconds,
        double similarityThreshold,
        int minClipMs,
        int cooldownSeconds,
        List<VoiceAction> escalation,
        List<EscalationStep> escalationSteps,
        int escalationWindowMinutes,
        Duration muteDuration,
        boolean notifyDiscord) {

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_REPEAT_COUNT = 3;
    public static final int DEFAULT_WINDOW_SECONDS = 60;
    public static final double DEFAULT_SIMILARITY_THRESHOLD = 0.84;
    public static final int DEFAULT_MIN_CLIP_MS = 350;
    public static final int DEFAULT_COOLDOWN_SECONDS = 15;
    public static final List<VoiceAction> DEFAULT_ESCALATION = List.of(VoiceAction.WARN, VoiceAction.MUTE);
    public static final int DEFAULT_ESCALATION_WINDOW_MINUTES = 5;
    public static final Duration DEFAULT_MUTE_DURATION = Duration.ofMinutes(5);
    public static final boolean DEFAULT_NOTIFY_DISCORD = true;

    public static final int MIN_REPEAT_COUNT = 2;
    public static final int MAX_REPEAT_COUNT = 20;
    public static final int MIN_WINDOW_SECONDS = 10;
    public static final int MAX_WINDOW_SECONDS = 600;
    public static final double MIN_SIMILARITY_THRESHOLD = 0.55;
    public static final double MAX_SIMILARITY_THRESHOLD = 0.98;
    public static final int MIN_CLIP_MS = 200;
    public static final int MAX_CLIP_MS = 3_000;
    public static final int MAX_COOLDOWN_SECONDS = 3_600;
    public static final int MIN_ESCALATION_WINDOW_MINUTES = 1;
    public static final int MAX_ESCALATION_WINDOW_MINUTES = 1_440;

    public SoundboardSpamConfig {
        repeatCount = Math.max(MIN_REPEAT_COUNT, Math.min(MAX_REPEAT_COUNT, repeatCount));
        windowSeconds = Math.max(MIN_WINDOW_SECONDS, Math.min(MAX_WINDOW_SECONDS, windowSeconds));
        similarityThreshold = Double.isFinite(similarityThreshold)
                ? Math.max(MIN_SIMILARITY_THRESHOLD, Math.min(MAX_SIMILARITY_THRESHOLD, similarityThreshold))
                : DEFAULT_SIMILARITY_THRESHOLD;
        minClipMs = Math.max(MIN_CLIP_MS, Math.min(MAX_CLIP_MS, minClipMs));
        cooldownSeconds = Math.max(0, Math.min(MAX_COOLDOWN_SECONDS, cooldownSeconds));
        if (escalationSteps != null && !escalationSteps.isEmpty()) {
            escalationSteps = List.copyOf(escalationSteps);
            escalation = escalationSteps.stream().map(EscalationStep::action).toList();
        } else {
            escalation = escalation == null || escalation.isEmpty() ? DEFAULT_ESCALATION : List.copyOf(escalation);
            escalationSteps = EscalationStep.fromActions(escalation);
        }
        escalationWindowMinutes = Math.max(MIN_ESCALATION_WINDOW_MINUTES,
                Math.min(MAX_ESCALATION_WINDOW_MINUTES, escalationWindowMinutes));
        Objects.requireNonNull(muteDuration, "muteDuration");
        if (!muteDuration.isPositive()) {
            muteDuration = DEFAULT_MUTE_DURATION;
        }
    }

    public SoundboardSpamConfig(
            boolean enabled,
            int repeatCount,
            int windowSeconds,
            double similarityThreshold,
            int minClipMs,
            int cooldownSeconds,
            List<VoiceAction> escalation,
            int escalationWindowMinutes,
            Duration muteDuration,
            boolean notifyDiscord) {
        this(enabled, repeatCount, windowSeconds, similarityThreshold, minClipMs, cooldownSeconds, escalation,
                escalation == null || escalation.isEmpty()
                        ? EscalationStep.fromActions(DEFAULT_ESCALATION)
                        : EscalationStep.fromActions(escalation),
                escalationWindowMinutes, muteDuration, notifyDiscord);
    }

    public static SoundboardSpamConfig withSteps(
            boolean enabled,
            int repeatCount,
            int windowSeconds,
            double similarityThreshold,
            int minClipMs,
            int cooldownSeconds,
            List<EscalationStep> escalationSteps,
            int escalationWindowMinutes,
            Duration muteDuration,
            boolean notifyDiscord) {
        return new SoundboardSpamConfig(enabled, repeatCount, windowSeconds, similarityThreshold, minClipMs,
                cooldownSeconds, DEFAULT_ESCALATION, escalationSteps, escalationWindowMinutes, muteDuration, notifyDiscord);
    }

    public static SoundboardSpamConfig defaults() {
        return new SoundboardSpamConfig(
                DEFAULT_ENABLED,
                DEFAULT_REPEAT_COUNT,
                DEFAULT_WINDOW_SECONDS,
                DEFAULT_SIMILARITY_THRESHOLD,
                DEFAULT_MIN_CLIP_MS,
                DEFAULT_COOLDOWN_SECONDS,
                DEFAULT_ESCALATION,
                DEFAULT_ESCALATION_WINDOW_MINUTES,
                DEFAULT_MUTE_DURATION,
                DEFAULT_NOTIFY_DISCORD);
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

    public Duration escalationWindow() {
        return Duration.ofMinutes(escalationWindowMinutes);
    }
}
