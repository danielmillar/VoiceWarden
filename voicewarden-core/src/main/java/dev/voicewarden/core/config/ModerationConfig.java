package dev.voicewarden.core.config;

import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.core.moderation.EscalationStep;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ModerationConfig(
        int flagThreshold,
        int windowMinutes,
        boolean networkStrikes,
        Map<FlagSeverity, List<VoiceAction>> escalation,
        Map<FlagSeverity, List<EscalationStep>> escalationSteps,
        String appealUrl,
        boolean autoWarnBuiltin,
        boolean autoMuteBuiltin) {

    public ModerationConfig(
            int flagThreshold,
            int windowMinutes,
            boolean networkStrikes,
            Map<FlagSeverity, List<VoiceAction>> escalation,
            String appealUrl,
            boolean autoWarnBuiltin,
            boolean autoMuteBuiltin) {
        this(flagThreshold, windowMinutes, networkStrikes, escalation, toSteps(escalation),
                appealUrl, autoWarnBuiltin, autoMuteBuiltin);
    }

    public ModerationConfig(
            int flagThreshold,
            int windowMinutes,
            boolean networkStrikes,
            Map<FlagSeverity, List<VoiceAction>> escalation,
            String appealUrl,
            boolean autoMuteBuiltin) {
        this(flagThreshold, windowMinutes, networkStrikes, escalation, toSteps(escalation),
                appealUrl, true, autoMuteBuiltin);
    }

    public static ModerationConfig withSteps(
            int flagThreshold,
            int windowMinutes,
            boolean networkStrikes,
            Map<FlagSeverity, List<EscalationStep>> escalationSteps,
            String appealUrl,
            boolean autoWarnBuiltin,
            boolean autoMuteBuiltin) {
        return new ModerationConfig(flagThreshold, windowMinutes, networkStrikes, toActions(escalationSteps),
                escalationSteps, appealUrl, autoWarnBuiltin, autoMuteBuiltin);
    }

    public ModerationConfig {
        EnumMap<FlagSeverity, List<EscalationStep>> stepCopy = new EnumMap<>(FlagSeverity.class);
        EnumMap<FlagSeverity, List<VoiceAction>> actionCopy = new EnumMap<>(FlagSeverity.class);
        if (escalationSteps != null) {
            escalationSteps.forEach((severity, steps) -> {
                List<EscalationStep> immutable = List.copyOf(steps);
                stepCopy.put(severity, immutable);
                actionCopy.put(severity, immutable.stream().map(EscalationStep::action).toList());
            });
        } else {
            escalation.forEach((severity, actions) -> {
                List<EscalationStep> steps = EscalationStep.fromActions(actions);
                stepCopy.put(severity, steps);
                actionCopy.put(severity, List.copyOf(actions));
            });
        }
        escalationSteps = Collections.unmodifiableMap(stepCopy);
        escalation = Collections.unmodifiableMap(actionCopy);
        Objects.requireNonNull(appealUrl, "appealUrl");
    }

    private static Map<FlagSeverity, List<EscalationStep>> toSteps(Map<FlagSeverity, List<VoiceAction>> actions) {
        EnumMap<FlagSeverity, List<EscalationStep>> out = new EnumMap<>(FlagSeverity.class);
        actions.forEach((severity, list) -> out.put(severity, EscalationStep.fromActions(list)));
        return out;
    }

    private static Map<FlagSeverity, List<VoiceAction>> toActions(Map<FlagSeverity, List<EscalationStep>> steps) {
        EnumMap<FlagSeverity, List<VoiceAction>> out = new EnumMap<>(FlagSeverity.class);
        steps.forEach((severity, list) -> out.put(severity, list.stream().map(EscalationStep::action).toList()));
        return out;
    }
}
