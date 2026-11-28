package dev.voicewarden.core.audio;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public record AcousticAbuseEvent(
        UUID playerId,
        Kind kind,
        double peakRms,
        double clippingRatio,
        int durationMs,
        short[] pcm16k,
        int hitCount,
        double score,
        String detail) {

    private static final double FULL_SCALE = 32_767.0;

    public enum Kind {
        CLIPPING("clipping"),
        LOUDNESS("loudness"),
        BURST_SPAM("burst spam"),
        SOUNDBOARD_REPEAT("soundboard"),
        MUSIC("music"),
        SOUND_EFFECT("sound effect");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public String configKey() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public AcousticAbuseEvent {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(pcm16k, "pcm16k");
        detail = detail == null ? "" : detail;
        hitCount = Math.max(1, hitCount);
    }

    public AcousticAbuseEvent(UUID playerId, Kind kind, double peakRms, double clippingRatio, int durationMs, short[] pcm16k) {
        this(playerId, kind, peakRms, clippingRatio, durationMs, pcm16k, 1, 0.0, "");
    }

    public static double peakLevel(double rms) {
        return Math.max(0, Math.min(1, rms / FULL_SCALE));
    }
}
