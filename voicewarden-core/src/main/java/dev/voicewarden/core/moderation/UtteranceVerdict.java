package dev.voicewarden.core.moderation;

import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.api.VoiceAction;
import java.util.Objects;
import java.util.Optional;

public record UtteranceVerdict(
        FlagSeverity severity,
        boolean confirmed,
        Optional<VoiceAction> action,
        Optional<EscalationStep> step,
        boolean strikeRecorded) {

    public UtteranceVerdict(FlagSeverity severity, boolean confirmed, Optional<VoiceAction> action) {
        this(severity, confirmed, action, Optional.empty(), false);
    }

    public UtteranceVerdict(
            FlagSeverity severity,
            boolean confirmed,
            Optional<VoiceAction> action,
            Optional<EscalationStep> step) {
        this(severity, confirmed, action, step, false);
    }

    public UtteranceVerdict {
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(step, "step");
        if (!confirmed && (action.isPresent() || step.isPresent() || strikeRecorded)) {
            throw new IllegalArgumentException("An unconfirmed verdict cannot carry an action");
        }
    }

    public static UtteranceVerdict unconfirmed(FlagSeverity severity) {
        return new UtteranceVerdict(severity, false, Optional.empty(), Optional.empty(), false);
    }

    public static UtteranceVerdict confirmed(FlagSeverity severity, Optional<VoiceAction> action) {
        return new UtteranceVerdict(severity, true, action, Optional.empty(), false);
    }

    public static UtteranceVerdict confirmed(
            FlagSeverity severity, Optional<VoiceAction> action, Optional<EscalationStep> step) {
        return new UtteranceVerdict(severity, true, action, step, false);
    }

    public static UtteranceVerdict confirmed(
            FlagSeverity severity, Optional<VoiceAction> action, Optional<EscalationStep> step, boolean strikeRecorded) {
        return new UtteranceVerdict(severity, true, action, step, strikeRecorded);
    }
}
