package dev.voicewarden.core.audio;

public record MicSpamConfig(
        boolean enabled,
        int clippingSampleThreshold,
        double clippingRatio,
        double rmsThreshold,
        int minDurationMs,
        int burstMinDurationMs,
        int burstCount,
        int burstWindowSeconds,
        AbusePolicy policy) implements AbusePolicy.Owner {

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_CLIPPING_SAMPLE_THRESHOLD = 28_000;
    public static final double DEFAULT_CLIPPING_RATIO = 0.12;
    public static final double DEFAULT_RMS_THRESHOLD = 15_000.0;
    public static final int DEFAULT_MIN_DURATION_MS = 800;
    public static final int DEFAULT_BURST_MIN_DURATION_MS = 250;
    public static final int DEFAULT_BURST_COUNT = 3;
    public static final int DEFAULT_BURST_WINDOW_SECONDS = 15;

    public static final int MIN_CLIPPING_SAMPLE_THRESHOLD = 1_000;
    public static final int MAX_CLIPPING_SAMPLE_THRESHOLD = 32_767;
    public static final double MIN_CLIPPING_RATIO = 0.01;
    public static final double MAX_CLIPPING_RATIO = 1.0;
    public static final double MIN_RMS_THRESHOLD = 1_000.0;
    public static final double MAX_RMS_THRESHOLD = 32_767.0;
    public static final int MIN_DURATION_MS = 100;
    public static final int MAX_DURATION_MS = 10_000;
    public static final int MIN_BURST_DURATION_MS = 100;
    public static final int MAX_BURST_DURATION_MS = 2_000;
    public static final int MIN_BURST_COUNT = 2;
    public static final int MAX_BURST_COUNT = 20;
    public static final int MIN_BURST_WINDOW_SECONDS = 3;
    public static final int MAX_BURST_WINDOW_SECONDS = 120;

    public MicSpamConfig {
        clippingSampleThreshold = Math.clamp(clippingSampleThreshold, MIN_CLIPPING_SAMPLE_THRESHOLD, MAX_CLIPPING_SAMPLE_THRESHOLD);
        clippingRatio = AbusePolicy.clampDouble(clippingRatio, MIN_CLIPPING_RATIO, MAX_CLIPPING_RATIO, DEFAULT_CLIPPING_RATIO);
        rmsThreshold = AbusePolicy.clampDouble(rmsThreshold, MIN_RMS_THRESHOLD, MAX_RMS_THRESHOLD, DEFAULT_RMS_THRESHOLD);
        minDurationMs = Math.clamp(minDurationMs, MIN_DURATION_MS, MAX_DURATION_MS);
        burstMinDurationMs = Math.clamp(burstMinDurationMs, MIN_BURST_DURATION_MS, MAX_BURST_DURATION_MS);
        burstCount = Math.clamp(burstCount, MIN_BURST_COUNT, MAX_BURST_COUNT);
        burstWindowSeconds = Math.clamp(burstWindowSeconds, MIN_BURST_WINDOW_SECONDS, MAX_BURST_WINDOW_SECONDS);
        policy = policy == null ? AbusePolicy.defaults() : policy;
    }

    public static MicSpamConfig defaults() {
        return new MicSpamConfig(
                DEFAULT_ENABLED, DEFAULT_CLIPPING_SAMPLE_THRESHOLD, DEFAULT_CLIPPING_RATIO, DEFAULT_RMS_THRESHOLD,
                DEFAULT_MIN_DURATION_MS, DEFAULT_BURST_MIN_DURATION_MS, DEFAULT_BURST_COUNT,
                DEFAULT_BURST_WINDOW_SECONDS, AbusePolicy.defaults());
    }
}
