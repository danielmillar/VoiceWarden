package dev.voicewarden.core.moderation;

import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public record ModerationSettings(
        int flagThreshold,
        Duration window,
        boolean networkStrikes,
        Map<FlagSeverity, List<EscalationStep>> escalationSteps,
        String appealUrl,
        boolean requireConfirmation,
        boolean autoWarnBuiltin,
        boolean autoMuteBuiltin) {

    public ModerationSettings {
        flagThreshold = Math.max(1, flagThreshold);
        Objects.requireNonNull(window, "window");
        if (!window.isPositive()) {
            throw new IllegalArgumentException("window must be positive");
        }
        EnumMap<FlagSeverity, List<EscalationStep>> stepCopy = new EnumMap<>(FlagSeverity.class);
        for (FlagSeverity severity : FlagSeverity.values()) {
            stepCopy.put(severity, List.copyOf(escalationSteps.getOrDefault(severity, List.of())));
        }
        escalationSteps = Collections.unmodifiableMap(stepCopy);
        appealUrl = appealUrl == null ? "" : appealUrl;
    }

    public static Map<FlagSeverity, List<EscalationStep>> stepsFromActions(Map<FlagSeverity, List<VoiceAction>> actions) {
        EnumMap<FlagSeverity, List<EscalationStep>> out = new EnumMap<>(FlagSeverity.class);
        actions.forEach((severity, list) -> out.put(severity, EscalationStep.fromActions(list)));
        return out;
    }

    public Optional<EscalationStep> stepFor(FlagSeverity severity, int strikes) {
        List<EscalationStep> ladder = escalationSteps.get(severity);
        if (ladder.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(ladder.get(Math.min(Math.max(0, strikes) / flagThreshold, ladder.size() - 1)));
    }

    public Optional<VoiceAction> actionFor(FlagSeverity severity, int strikes) {
        return stepFor(severity, strikes).map(EscalationStep::action);
    }

    public boolean isReportOnly(FlagSeverity severity) {
        List<EscalationStep> ladder = escalationSteps.get(severity);
        return !ladder.isEmpty() && ladder.stream().allMatch(step -> step.action() == VoiceAction.REPORT && !step.isCommand());
    }
}
