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
        Map<FlagSeverity, List<VoiceAction>> escalation,
        Map<FlagSeverity, List<EscalationStep>> escalationSteps,
        boolean requireConfirmation,
        boolean autoWarnBuiltin,
        boolean autoMuteBuiltin) {

    public ModerationSettings(
            int flagThreshold,
            Duration window,
            Map<FlagSeverity, List<VoiceAction>> escalation,
            boolean requireConfirmation,
            boolean autoWarnBuiltin,
            boolean autoMuteBuiltin) {
        this(flagThreshold, window, escalation, toSteps(escalation), requireConfirmation, autoWarnBuiltin, autoMuteBuiltin);
    }

    public ModerationSettings(
            int flagThreshold,
            Duration window,
            Map<FlagSeverity, List<VoiceAction>> escalation,
            boolean requireConfirmation,
            boolean autoMuteBuiltin) {
        this(flagThreshold, window, escalation, toSteps(escalation), requireConfirmation, true, autoMuteBuiltin);
    }

    public static ModerationSettings withSteps(
            int flagThreshold,
            Duration window,
            Map<FlagSeverity, List<EscalationStep>> escalationSteps,
            boolean requireConfirmation,
            boolean autoWarnBuiltin,
            boolean autoMuteBuiltin) {
        return new ModerationSettings(flagThreshold, window, toActions(escalationSteps), escalationSteps,
                requireConfirmation, autoWarnBuiltin, autoMuteBuiltin);
    }

    public ModerationSettings {
        flagThreshold = Math.max(1, flagThreshold);
        Objects.requireNonNull(window, "window");
        if (!window.isPositive()) {
            throw new IllegalArgumentException("window must be positive");
        }
        EnumMap<FlagSeverity, List<EscalationStep>> stepCopy = new EnumMap<>(FlagSeverity.class);
        EnumMap<FlagSeverity, List<VoiceAction>> actionCopy = new EnumMap<>(FlagSeverity.class);
        for (FlagSeverity severity : FlagSeverity.values()) {
            List<EscalationStep> steps = escalationSteps != null
                    ? List.copyOf(escalationSteps.getOrDefault(severity, List.of()))
                    : EscalationStep.fromActions(escalation.getOrDefault(severity, List.of()));
            stepCopy.put(severity, steps);
            actionCopy.put(severity, steps.stream().map(EscalationStep::action).toList());
        }
        escalationSteps = Collections.unmodifiableMap(stepCopy);
        escalation = Collections.unmodifiableMap(actionCopy);
    }

    public Optional<EscalationStep> stepFor(FlagSeverity severity, int strikes) {
        List<EscalationStep> ladder = escalationSteps.get(severity);
        if (ladder.isEmpty()) {
            return Optional.empty();
        }
        int step = Math.min(Math.max(0, strikes) / flagThreshold, ladder.size() - 1);
        return Optional.of(ladder.get(step));
    }

    public Optional<VoiceAction> actionFor(FlagSeverity severity, int strikes) {
        return stepFor(severity, strikes).map(EscalationStep::action);
    }

    public boolean isReportOnly(FlagSeverity severity) {
        List<EscalationStep> ladder = escalationSteps.get(severity);
        return !ladder.isEmpty() && ladder.stream().allMatch(step -> step.action() == VoiceAction.REPORT && !step.isCommand());
    }

    private static Map<FlagSeverity, List<EscalationStep>> toSteps(Map<FlagSeverity, List<VoiceAction>> actions) {
        EnumMap<FlagSeverity, List<EscalationStep>> out = new EnumMap<>(FlagSeverity.class);
        if (actions != null) {
            actions.forEach((severity, list) -> out.put(severity, EscalationStep.fromActions(list)));
        }
        return out;
    }

    private static Map<FlagSeverity, List<VoiceAction>> toActions(Map<FlagSeverity, List<EscalationStep>> steps) {
        EnumMap<FlagSeverity, List<VoiceAction>> out = new EnumMap<>(FlagSeverity.class);
        if (steps != null) {
            steps.forEach((severity, list) -> out.put(severity, list.stream().map(EscalationStep::action).toList()));
        }
        return out;
    }
}
