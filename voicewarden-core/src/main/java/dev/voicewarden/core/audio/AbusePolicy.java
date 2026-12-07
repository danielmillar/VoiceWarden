package dev.voicewarden.core.audio;

import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.core.moderation.EscalationStep;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

public record AbusePolicy(
        int cooldownSeconds,
        List<EscalationStep> escalationSteps,
        int escalationWindowMinutes,
        Duration muteDuration,
        boolean notifyDiscord) {

    public static final int DEFAULT_COOLDOWN_SECONDS = 15;
    public static final List<VoiceAction> DEFAULT_ESCALATION = List.of(VoiceAction.WARN, VoiceAction.MUTE);
    public static final List<EscalationStep> DEFAULT_ESCALATION_STEPS = EscalationStep.fromActions(DEFAULT_ESCALATION);
    public static final int DEFAULT_WINDOW_MINUTES = 5;
    public static final Duration DEFAULT_MUTE_DURATION = Duration.ofMinutes(5);
    public static final boolean DEFAULT_NOTIFY_DISCORD = true;

    public static final int MAX_COOLDOWN_SECONDS = 3_600;
    public static final int MIN_WINDOW_MINUTES = 1;
    public static final int MAX_WINDOW_MINUTES = 1_440;

    public AbusePolicy {
        cooldownSeconds = Math.clamp(cooldownSeconds, 0, MAX_COOLDOWN_SECONDS);
        escalationSteps = escalationSteps == null || escalationSteps.isEmpty()
                ? DEFAULT_ESCALATION_STEPS
                : List.copyOf(escalationSteps);
        escalationWindowMinutes = Math.clamp(escalationWindowMinutes, MIN_WINDOW_MINUTES, MAX_WINDOW_MINUTES);
        Objects.requireNonNull(muteDuration, "muteDuration");
        if (!muteDuration.isPositive()) {
            muteDuration = DEFAULT_MUTE_DURATION;
        }
    }

    public static AbusePolicy defaults() {
        return defaults(DEFAULT_COOLDOWN_SECONDS);
    }

    public static AbusePolicy defaults(int cooldownSeconds) {
        return new AbusePolicy(cooldownSeconds, DEFAULT_ESCALATION_STEPS, DEFAULT_WINDOW_MINUTES,
                DEFAULT_MUTE_DURATION, DEFAULT_NOTIFY_DISCORD);
    }

    public List<VoiceAction> escalation() {
        return escalationSteps.stream().map(EscalationStep::action).toList();
    }

    public EscalationStep stepForHit(int hitNumber) {
        return escalationSteps.get(Math.clamp(hitNumber - 1, 0, escalationSteps.size() - 1));
    }

    public VoiceAction actionForHit(int hitNumber) {
        return stepForHit(hitNumber).action();
    }

    public Duration cooldown() {
        return Duration.ofSeconds(cooldownSeconds);
    }

    public Duration escalationWindow() {
        return Duration.ofMinutes(escalationWindowMinutes);
    }

    static double clampDouble(double value, double min, double max, double fallback) {
        return Double.isFinite(value) ? Math.clamp(value, min, max) : fallback;
    }

    public interface Owner {
        boolean enabled();
        AbusePolicy policy();

        default int cooldownSeconds() { return policy().cooldownSeconds(); }
        default List<EscalationStep> escalationSteps() { return policy().escalationSteps(); }
        default List<VoiceAction> escalation() { return policy().escalation(); }
        default int escalationWindowMinutes() { return policy().escalationWindowMinutes(); }
        default Duration muteDuration() { return policy().muteDuration(); }
        default boolean notifyDiscord() { return policy().notifyDiscord(); }
        default EscalationStep stepForHit(int hitNumber) { return policy().stepForHit(hitNumber); }
        default VoiceAction actionForHit(int hitNumber) { return policy().actionForHit(hitNumber); }
        default Duration cooldown() { return policy().cooldown(); }
        default Duration escalationWindow() { return policy().escalationWindow(); }
    }
}
