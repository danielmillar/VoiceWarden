package dev.voicewarden.core.audio;

public record SoundboardSpamConfig(
        boolean enabled,
        int repeatCount,
        int windowSeconds,
        double similarityThreshold,
        int minClipMs,
        AbusePolicy policy) implements AbusePolicy.Owner {

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_REPEAT_COUNT = 3;
    public static final int DEFAULT_WINDOW_SECONDS = 60;
    public static final double DEFAULT_SIMILARITY_THRESHOLD = 0.84;
    public static final int DEFAULT_MIN_CLIP_MS = 350;

    public static final int MIN_REPEAT_COUNT = 2;
    public static final int MAX_REPEAT_COUNT = 20;
    public static final int MIN_WINDOW_SECONDS = 10;
    public static final int MAX_WINDOW_SECONDS = 600;
    public static final double MIN_SIMILARITY_THRESHOLD = 0.55;
    public static final double MAX_SIMILARITY_THRESHOLD = 0.98;
    public static final int MIN_CLIP_MS = 200;
    public static final int MAX_CLIP_MS = 3_000;

    public SoundboardSpamConfig {
        repeatCount = Math.clamp(repeatCount, MIN_REPEAT_COUNT, MAX_REPEAT_COUNT);
        windowSeconds = Math.clamp(windowSeconds, MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS);
        similarityThreshold = AbusePolicy.clampDouble(
                similarityThreshold, MIN_SIMILARITY_THRESHOLD, MAX_SIMILARITY_THRESHOLD, DEFAULT_SIMILARITY_THRESHOLD);
        minClipMs = Math.clamp(minClipMs, MIN_CLIP_MS, MAX_CLIP_MS);
        policy = policy == null ? AbusePolicy.defaults() : policy;
    }

    public static SoundboardSpamConfig defaults() {
        return new SoundboardSpamConfig(
                DEFAULT_ENABLED, DEFAULT_REPEAT_COUNT, DEFAULT_WINDOW_SECONDS,
                DEFAULT_SIMILARITY_THRESHOLD, DEFAULT_MIN_CLIP_MS, AbusePolicy.defaults());
    }
}
