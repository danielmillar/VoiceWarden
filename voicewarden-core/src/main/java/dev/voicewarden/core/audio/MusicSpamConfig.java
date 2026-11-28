package dev.voicewarden.core.audio;

import dev.voicewarden.api.VoiceAction;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

public record MusicSpamConfig(
        boolean enabled,
        TaggingModel model,
        double threshold,
        int minDurationSeconds,
        int detectionWindowSeconds,
        int cooldownSeconds,
        List<VoiceAction> escalation,
        int escalationWindowMinutes,
        Duration muteDuration,
        boolean notifyDiscord,
        SoundEffects soundEffects) {

    public enum TaggingModel {
        TINY,
        MINI
    }

    public record SoundEffects(
            boolean enabled,
            double threshold,
            int repeatCount,
            int windowSeconds,
            int cooldownSeconds,
            List<VoiceAction> escalation,
            int escalationWindowMinutes,
            Duration muteDuration,
            boolean notifyDiscord,
            List<String> tags) {

        public static final boolean DEFAULT_ENABLED = true;
        public static final double DEFAULT_THRESHOLD = 0.45;
        public static final int DEFAULT_REPEAT_COUNT = 2;
        public static final int DEFAULT_WINDOW_SECONDS = 30;
        public static final int DEFAULT_COOLDOWN_SECONDS = 15;
        public static final List<VoiceAction> DEFAULT_ESCALATION = List.of(VoiceAction.WARN, VoiceAction.MUTE);
        public static final int DEFAULT_ESCALATION_WINDOW_MINUTES = 5;
        public static final Duration DEFAULT_MUTE_DURATION = Duration.ofMinutes(5);
        public static final boolean DEFAULT_NOTIFY_DISCORD = true;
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
                "Burping, eructation",
                "Screaming",
                "Wail, moan",
                "Baby cry, infant cry",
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
        public static final int MAX_COOLDOWN_SECONDS = 3_600;
        public static final int MIN_ESCALATION_WINDOW_MINUTES = 1;
        public static final int MAX_ESCALATION_WINDOW_MINUTES = 1_440;

        public SoundEffects {
            threshold = Double.isFinite(threshold)
                    ? Math.max(MIN_THRESHOLD, Math.min(MAX_THRESHOLD, threshold))
                    : DEFAULT_THRESHOLD;
            repeatCount = Math.max(MIN_REPEAT_COUNT, Math.min(MAX_REPEAT_COUNT, repeatCount));
            windowSeconds = Math.max(MIN_WINDOW_SECONDS, Math.min(MAX_WINDOW_SECONDS, windowSeconds));
            cooldownSeconds = Math.max(0, Math.min(MAX_COOLDOWN_SECONDS, cooldownSeconds));
            escalation = escalation == null || escalation.isEmpty() ? DEFAULT_ESCALATION : List.copyOf(escalation);
            escalationWindowMinutes = Math.max(MIN_ESCALATION_WINDOW_MINUTES,
                    Math.min(MAX_ESCALATION_WINDOW_MINUTES, escalationWindowMinutes));
            Objects.requireNonNull(muteDuration, "muteDuration");
            if (!muteDuration.isPositive()) {
                muteDuration = DEFAULT_MUTE_DURATION;
            }
            tags = tags == null ? DEFAULT_TAGS : List.copyOf(tags);
        }

        public static SoundEffects defaults() {
            return new SoundEffects(
                    DEFAULT_ENABLED,
                    DEFAULT_THRESHOLD,
                    DEFAULT_REPEAT_COUNT,
                    DEFAULT_WINDOW_SECONDS,
                    DEFAULT_COOLDOWN_SECONDS,
                    DEFAULT_ESCALATION,
                    DEFAULT_ESCALATION_WINDOW_MINUTES,
                    DEFAULT_MUTE_DURATION,
                    DEFAULT_NOTIFY_DISCORD,
                    DEFAULT_TAGS);
        }

        public VoiceAction actionForHit(int hitNumber) {
            int index = Math.min(Math.max(0, hitNumber - 1), escalation.size() - 1);
            return escalation.get(index);
        }

        public Duration cooldown() {
            return Duration.ofSeconds(cooldownSeconds);
        }

        public Duration escalationWindow() {
            return Duration.ofMinutes(escalationWindowMinutes);
        }
    }

    public static final boolean DEFAULT_ENABLED = true;
    public static final TaggingModel DEFAULT_MODEL = TaggingModel.TINY;
    public static final double DEFAULT_THRESHOLD = 0.50;
    public static final int DEFAULT_MIN_DURATION_SECONDS = 8;
    public static final int DEFAULT_DETECTION_WINDOW_SECONDS = 20;
    public static final int DEFAULT_COOLDOWN_SECONDS = 20;
    public static final List<VoiceAction> DEFAULT_ESCALATION = List.of(VoiceAction.WARN, VoiceAction.MUTE);
    public static final int DEFAULT_ESCALATION_WINDOW_MINUTES = 5;
    public static final Duration DEFAULT_MUTE_DURATION = Duration.ofMinutes(5);
    public static final boolean DEFAULT_NOTIFY_DISCORD = true;

    public static final double MIN_THRESHOLD = 0.05;
    public static final double MAX_THRESHOLD = 0.95;
    public static final int MIN_DURATION_SECONDS = 3;
    public static final int MAX_DURATION_SECONDS = 120;
    public static final int MIN_DETECTION_WINDOW_SECONDS = 5;
    public static final int MAX_DETECTION_WINDOW_SECONDS = 300;
    public static final int MAX_COOLDOWN_SECONDS = 3_600;
    public static final int MIN_ESCALATION_WINDOW_MINUTES = 1;
    public static final int MAX_ESCALATION_WINDOW_MINUTES = 1_440;

    public MusicSpamConfig {
        model = model == null ? DEFAULT_MODEL : model;
        threshold = Double.isFinite(threshold)
                ? Math.max(MIN_THRESHOLD, Math.min(MAX_THRESHOLD, threshold))
                : DEFAULT_THRESHOLD;
        minDurationSeconds = Math.max(MIN_DURATION_SECONDS, Math.min(MAX_DURATION_SECONDS, minDurationSeconds));
        detectionWindowSeconds = Math.max(Math.max(MIN_DETECTION_WINDOW_SECONDS, minDurationSeconds),
                Math.min(MAX_DETECTION_WINDOW_SECONDS, detectionWindowSeconds));
        cooldownSeconds = Math.max(0, Math.min(MAX_COOLDOWN_SECONDS, cooldownSeconds));
        escalation = escalation == null || escalation.isEmpty() ? DEFAULT_ESCALATION : List.copyOf(escalation);
        escalationWindowMinutes = Math.max(MIN_ESCALATION_WINDOW_MINUTES,
                Math.min(MAX_ESCALATION_WINDOW_MINUTES, escalationWindowMinutes));
        Objects.requireNonNull(muteDuration, "muteDuration");
        if (!muteDuration.isPositive()) {
            muteDuration = DEFAULT_MUTE_DURATION;
        }
        soundEffects = soundEffects == null ? SoundEffects.defaults() : soundEffects;
    }

    public static MusicSpamConfig defaults() {
        return new MusicSpamConfig(
                DEFAULT_ENABLED,
                DEFAULT_MODEL,
                DEFAULT_THRESHOLD,
                DEFAULT_MIN_DURATION_SECONDS,
                DEFAULT_DETECTION_WINDOW_SECONDS,
                DEFAULT_COOLDOWN_SECONDS,
                DEFAULT_ESCALATION,
                DEFAULT_ESCALATION_WINDOW_MINUTES,
                DEFAULT_MUTE_DURATION,
                DEFAULT_NOTIFY_DISCORD,
                SoundEffects.defaults());
    }

    public boolean taggingRequired() {
        return enabled || (soundEffects.enabled() && !soundEffects.tags().isEmpty());
    }

    public VoiceAction actionForHit(int hitNumber) {
        int index = Math.min(Math.max(0, hitNumber - 1), escalation.size() - 1);
        return escalation.get(index);
    }

    public Duration cooldown() {
        return Duration.ofSeconds(cooldownSeconds);
    }

    public Duration escalationWindow() {
        return Duration.ofMinutes(escalationWindowMinutes);
    }
}
