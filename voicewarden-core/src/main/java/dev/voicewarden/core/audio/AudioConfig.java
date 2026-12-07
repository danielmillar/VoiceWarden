package dev.voicewarden.core.audio;

public record AudioConfig(
        int silenceThresholdMs,
        int minAudioDurationMs,
        int maxUtteranceSeconds,
        boolean liveDetection,
        int liveChunkMs,
        int preRollMs,
        double vadRmsThreshold,
        int workerThreads,
        int workerQueueCapacity,
        int framePoolCapacity,
        int maxOpusFrameBytes,
        MicSpamConfig micSpam,
        SoundboardSpamConfig soundboardSpam,
        MusicSpamConfig musicSpam) {

    public static final int DEFAULT_SILENCE_THRESHOLD_MS = 500;
    public static final int DEFAULT_MIN_AUDIO_DURATION_MS = 200;
    public static final int DEFAULT_MAX_UTTERANCE_SECONDS = 15;
    public static final boolean DEFAULT_LIVE_DETECTION = true;
    public static final int DEFAULT_LIVE_CHUNK_MS = 200;
    public static final int DEFAULT_PRE_ROLL_MS = 200;
    public static final double DEFAULT_VAD_RMS_THRESHOLD = 220.0;
    public static final int DEFAULT_WORKER_THREADS = 2;
    public static final int DEFAULT_WORKER_QUEUE_CAPACITY = 512;
    public static final int DEFAULT_FRAME_POOL_CAPACITY = 2048;
    public static final int DEFAULT_MAX_OPUS_FRAME_BYTES = 1276;

    public static final int MIN_SILENCE_THRESHOLD_MS = 20;
    public static final int MAX_SILENCE_THRESHOLD_MS = 10_000;
    public static final int MAX_MIN_AUDIO_DURATION_MS = 10_000;
    public static final int MIN_UTTERANCE_SECONDS = 5;
    public static final int MAX_UTTERANCE_SECONDS = 60;
    public static final int MIN_LIVE_CHUNK_MS = 20;
    public static final int MAX_LIVE_CHUNK_MS = 5_000;
    public static final int MAX_PRE_ROLL_MS = 2_000;
    public static final double MIN_VAD_RMS_THRESHOLD = 1.0;
    public static final double MAX_VAD_RMS_THRESHOLD = 32_767.0;
    public static final int MIN_WORKER_THREADS = 1;
    public static final int MAX_WORKER_THREADS = 16;
    public static final int MIN_QUEUE_CAPACITY = 16;
    public static final int MAX_QUEUE_CAPACITY = 1 << 20;
    public static final int MIN_POOL_CAPACITY = 16;
    public static final int MAX_POOL_CAPACITY = 1 << 20;
    public static final int MIN_OPUS_FRAME_BYTES = 64;
    public static final int MAX_OPUS_FRAME_BYTES = 8_192;

    public AudioConfig {
        silenceThresholdMs = Math.clamp(silenceThresholdMs, MIN_SILENCE_THRESHOLD_MS, MAX_SILENCE_THRESHOLD_MS);
        minAudioDurationMs = Math.clamp(minAudioDurationMs, 0, MAX_MIN_AUDIO_DURATION_MS);
        maxUtteranceSeconds = Math.clamp(maxUtteranceSeconds, MIN_UTTERANCE_SECONDS, MAX_UTTERANCE_SECONDS);
        liveChunkMs = Math.clamp(liveChunkMs, MIN_LIVE_CHUNK_MS, MAX_LIVE_CHUNK_MS);
        preRollMs = Math.clamp(preRollMs, 0, MAX_PRE_ROLL_MS);
        vadRmsThreshold = AbusePolicy.clampDouble(
                vadRmsThreshold, MIN_VAD_RMS_THRESHOLD, MAX_VAD_RMS_THRESHOLD, DEFAULT_VAD_RMS_THRESHOLD);
        workerThreads = Math.clamp(workerThreads, MIN_WORKER_THREADS, MAX_WORKER_THREADS);
        workerQueueCapacity = Math.clamp(workerQueueCapacity, MIN_QUEUE_CAPACITY, MAX_QUEUE_CAPACITY);
        framePoolCapacity = Math.clamp(framePoolCapacity, MIN_POOL_CAPACITY, MAX_POOL_CAPACITY);
        maxOpusFrameBytes = Math.clamp(maxOpusFrameBytes, MIN_OPUS_FRAME_BYTES, MAX_OPUS_FRAME_BYTES);
        micSpam = micSpam == null ? MicSpamConfig.defaults() : micSpam;
        soundboardSpam = soundboardSpam == null ? SoundboardSpamConfig.defaults() : soundboardSpam;
        musicSpam = musicSpam == null ? MusicSpamConfig.defaults() : musicSpam;
    }

    public static AudioConfig defaults() {
        return new AudioConfig(
                DEFAULT_SILENCE_THRESHOLD_MS, DEFAULT_MIN_AUDIO_DURATION_MS, DEFAULT_MAX_UTTERANCE_SECONDS,
                DEFAULT_LIVE_DETECTION, DEFAULT_LIVE_CHUNK_MS, DEFAULT_PRE_ROLL_MS, DEFAULT_VAD_RMS_THRESHOLD,
                DEFAULT_WORKER_THREADS, DEFAULT_WORKER_QUEUE_CAPACITY, DEFAULT_FRAME_POOL_CAPACITY,
                DEFAULT_MAX_OPUS_FRAME_BYTES, MicSpamConfig.defaults(), SoundboardSpamConfig.defaults(),
                MusicSpamConfig.defaults());
    }

    public int silenceThresholdSamples16k() {
        return silenceThresholdMs * AudioFormat.SAMPLES_PER_MS_16K;
    }

    public int minAudioSamples16k() {
        return minAudioDurationMs * AudioFormat.SAMPLES_PER_MS_16K;
    }

    public int maxUtteranceSamples16k() {
        return maxUtteranceSeconds * AudioFormat.SAMPLE_RATE_16K;
    }

    public int liveChunkSamples16k() {
        return liveChunkMs * AudioFormat.SAMPLES_PER_MS_16K;
    }

    public int preRollSamples16k() {
        return preRollMs * AudioFormat.SAMPLES_PER_MS_16K;
    }
}
