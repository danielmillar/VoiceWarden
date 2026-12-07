package dev.voicewarden.core.audio;

import java.util.List;

public record MusicSpamConfig(
        boolean enabled,
        TaggingModel model,
        double threshold,
        int minDurationSeconds,
        int detectionWindowSeconds,
        AbusePolicy policy,
        SoundEffects soundEffects) implements AbusePolicy.Owner {

    public enum TaggingModel {
        TINY,
        MINI
    }

    public record SoundEffects(
            boolean enabled,
            double threshold,
            int repeatCount,
            int windowSeconds,
            AbusePolicy policy,
            List<String> tags) implements AbusePolicy.Owner {

        public static final boolean DEFAULT_ENABLED = true;
        public static final double DEFAULT_THRESHOLD = 0.45;
        public static final int DEFAULT_REPEAT_COUNT = 2;
        public static final int DEFAULT_WINDOW_SECONDS = 30;
        public static final List<String> DEFAULT_TAGS = List.of(
                "Air horn, truck horn",
                "Vehicle horn, car horn, honking",
                "Train horn",
                "Foghorn",
                "Siren",
                "Civil defense siren",
                "Police car (siren)",
                "Ambulance (siren)",
                "Fire engine, fire truck (siren)",
                "Alarm",
                "Car alarm",
                "Alarm clock",
                "Smoke detector, smoke alarm",
                "Fire alarm",
                "Buzzer",
                "Beep, bleep",
                "Reversing beeps",
                "Ringtone",
                "Telephone bell ringing",
                "Telephone dialing, DTMF",
                "Fart",
                "Boom",
                "Explosion",
                "Gunshot, gunfire",
                "Sound effect",
                "Speech synthesizer",
                "Static",
                "White noise",
                "Pink noise",
                "Distortion",
                "Mains hum");

        public static final double MIN_THRESHOLD = 0.05;
        public static final double MAX_THRESHOLD = 0.95;
        public static final int MIN_REPEAT_COUNT = 1;
        public static final int MAX_REPEAT_COUNT = 20;
        public static final int MIN_WINDOW_SECONDS = 5;
        public static final int MAX_WINDOW_SECONDS = 600;

        public SoundEffects {
            threshold = AbusePolicy.clampDouble(threshold, MIN_THRESHOLD, MAX_THRESHOLD, DEFAULT_THRESHOLD);
            repeatCount = Math.clamp(repeatCount, MIN_REPEAT_COUNT, MAX_REPEAT_COUNT);
            windowSeconds = Math.clamp(windowSeconds, MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS);
            policy = policy == null ? AbusePolicy.defaults() : policy;
            tags = tags == null ? DEFAULT_TAGS : List.copyOf(tags);
        }

        public static SoundEffects defaults() {
            return new SoundEffects(DEFAULT_ENABLED, DEFAULT_THRESHOLD, DEFAULT_REPEAT_COUNT,
                    DEFAULT_WINDOW_SECONDS, AbusePolicy.defaults(), DEFAULT_TAGS);
        }
    }

    public static final boolean DEFAULT_ENABLED = true;
    public static final TaggingModel DEFAULT_MODEL = TaggingModel.TINY;
    public static final double DEFAULT_THRESHOLD = 0.50;
    public static final int DEFAULT_MIN_DURATION_SECONDS = 8;
    public static final int DEFAULT_DETECTION_WINDOW_SECONDS = 20;
    public static final int DEFAULT_COOLDOWN_SECONDS = 20;

    public static final double MIN_THRESHOLD = 0.05;
    public static final double MAX_THRESHOLD = 0.95;
    public static final int MIN_DURATION_SECONDS = 3;
    public static final int MAX_DURATION_SECONDS = 120;
    public static final int MIN_DETECTION_WINDOW_SECONDS = 5;
    public static final int MAX_DETECTION_WINDOW_SECONDS = 300;

    public MusicSpamConfig {
        model = model == null ? DEFAULT_MODEL : model;
        threshold = AbusePolicy.clampDouble(threshold, MIN_THRESHOLD, MAX_THRESHOLD, DEFAULT_THRESHOLD);
        minDurationSeconds = Math.clamp(minDurationSeconds, MIN_DURATION_SECONDS, MAX_DURATION_SECONDS);
        detectionWindowSeconds = Math.clamp(
                detectionWindowSeconds, Math.max(MIN_DETECTION_WINDOW_SECONDS, minDurationSeconds), MAX_DETECTION_WINDOW_SECONDS);
        policy = policy == null ? AbusePolicy.defaults(DEFAULT_COOLDOWN_SECONDS) : policy;
        soundEffects = soundEffects == null ? SoundEffects.defaults() : soundEffects;
    }

    public static MusicSpamConfig defaults() {
        return new MusicSpamConfig(
                DEFAULT_ENABLED, DEFAULT_MODEL, DEFAULT_THRESHOLD, DEFAULT_MIN_DURATION_SECONDS,
                DEFAULT_DETECTION_WINDOW_SECONDS, AbusePolicy.defaults(DEFAULT_COOLDOWN_SECONDS),
                SoundEffects.defaults());
    }

    public boolean taggingRequired() {
        return enabled || (soundEffects.enabled() && !soundEffects.tags().isEmpty());
    }
}
