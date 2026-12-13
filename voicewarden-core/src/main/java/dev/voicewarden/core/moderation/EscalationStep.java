package dev.voicewarden.core.moderation;

import dev.voicewarden.api.VoiceAction;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

public record EscalationStep(
        VoiceAction action,
        boolean customDuration,
        Duration duration,
        String command) {

    public EscalationStep {
        Objects.requireNonNull(action, "action");
        if (customDuration && action != VoiceAction.MUTE) {
            throw new IllegalArgumentException("Only mute steps may specify a custom duration");
        }
        if (duration != null && !duration.isPositive()) {
            throw new IllegalArgumentException("Step mute duration must be positive");
        }
        if (action == VoiceAction.COMMAND && command == null) {
            throw new IllegalArgumentException("Command steps must specify a command");
        }
        if (command != null) {
            if (action != VoiceAction.COMMAND) {
                throw new IllegalArgumentException("Only command steps may specify a command");
            }
            command = command.strip();
            if (command.isEmpty()) {
                throw new IllegalArgumentException("Command step must not be blank");
            }
        }
    }

    public static EscalationStep of(VoiceAction action) {
        return new EscalationStep(Objects.requireNonNull(action, "action"), false, null, null);
    }

    public static EscalationStep report() {
        return of(VoiceAction.REPORT);
    }

    public static EscalationStep warn() {
        return of(VoiceAction.WARN);
    }

    public static EscalationStep mute() {
        return of(VoiceAction.MUTE);
    }

    public static EscalationStep muteFor(Duration duration) {
        return new EscalationStep(VoiceAction.MUTE, true, duration, null);
    }

    public static EscalationStep command(String command) {
        return new EscalationStep(VoiceAction.COMMAND, false, null, Objects.requireNonNull(command, "command"));
    }

    public static List<EscalationStep> fromActions(List<VoiceAction> actions) {
        Objects.requireNonNull(actions, "actions");
        return actions.stream().map(EscalationStep::of).toList();
    }

    public static EscalationStep parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Escalation step is blank");
        }
        String trimmed = raw.strip();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("report")) {
            return report();
        }
        if (lower.equals("warn")) {
            return warn();
        }
        if (lower.equals("mute")) {
            return mute();
        }
        if (lower.startsWith("mute:")) {
            String spec = trimmed.substring(5).strip();
            Optional<Duration> parsed = DurationParser.parse(spec);
            return muteFor(parsed.orElse(null));
        }
        if (lower.startsWith("cmd:")) {
            return command(trimmed.substring(4));
        }
        if (lower.startsWith("command:")) {
            return command(trimmed.substring(8));
        }
        throw new IllegalArgumentException(
                "Unknown escalation step '" + raw + "'. Use report, warn, mute, mute:<duration>, or cmd:<command>");
    }

    public boolean isCommand() {
        return action == VoiceAction.COMMAND;
    }

    public boolean isPermanentMute() {
        return action == VoiceAction.MUTE && customDuration && duration == null;
    }

    public Optional<Duration> customMuteDuration() {
        return Optional.ofNullable(duration);
    }

    public Optional<String> commandTemplate() {
        return Optional.ofNullable(command);
    }

    public String format() {
        if (command != null) {
            return "cmd:" + command;
        }
        if (action == VoiceAction.MUTE && customDuration) {
            return duration == null ? "mute:permanent" : "mute:" + DurationParser.format(duration).replace(" ", "");
        }
        return action.name().toLowerCase(Locale.ROOT);
    }
}
