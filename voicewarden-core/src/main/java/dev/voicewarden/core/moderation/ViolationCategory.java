package dev.voicewarden.core.moderation;

import dev.voicewarden.api.FlagSeverity;
import dev.voicewarden.core.audio.AcousticAbuseEvent;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

public enum ViolationCategory {
    MILD("mild"),
    MODERATE("moderate"),
    SEVERE("severe"),
    MIC_SPAM("mic_spam"),
    SOUNDBOARD_SPAM("soundboard_spam"),
    MUSIC_SPAM("music_spam"),
    SOUND_EFFECTS("sound_effects");

    private final String configKey;

    ViolationCategory(String configKey) {
        this.configKey = configKey;
    }

    public String configKey() {
        return configKey;
    }

    public static ViolationCategory of(FlagSeverity severity) {
        Objects.requireNonNull(severity, "severity");
        return switch (severity) {
            case MILD -> MILD;
            case MODERATE -> MODERATE;
            case SEVERE -> SEVERE;
        };
    }

    public static ViolationCategory of(AcousticAbuseEvent.Kind kind) {
        Objects.requireNonNull(kind, "kind");
        return switch (kind) {
            case CLIPPING, LOUDNESS, BURST_SPAM -> MIC_SPAM;
            case SOUNDBOARD_REPEAT -> SOUNDBOARD_SPAM;
            case MUSIC -> MUSIC_SPAM;
            case SOUND_EFFECT -> SOUND_EFFECTS;
        };
    }

    public static Optional<ViolationCategory> fromConfigKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT).replace('-', '_');
        for (ViolationCategory category : values()) {
            if (category.configKey.equals(normalized)) {
                return Optional.of(category);
            }
        }
        return Optional.empty();
    }
}
