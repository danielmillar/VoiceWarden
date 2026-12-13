package dev.voicewarden.core.config;

import dev.voicewarden.api.FlagSeverity;
import java.util.Objects;

public record EngineConfig(
        Profile profile,
        int threads,
        int maxMemoryMb,
        String modelsDir,
        boolean autoDownload,
        int nicePriority,
        boolean doubleCheckEnabled,
        boolean requireConfirmation,
        SileroVadConfig sileroVad,
        boolean doubleCheckAccurateProfile,
        DoubleCheckMinSeverity doubleCheckMinSeverity) {

    public enum Profile {
        ENGLISH(true, true, true),
        ENGLISH_ACCURATE(true, false, false),
        MULTILANG(false, false, false),
        MULTILANG_GLOBAL(false, false, false);

        private final boolean hasDoubleCheckVerifier;
        private final boolean defaultDoubleCheck;
        private final boolean supportsStreaming;

        Profile(boolean hasDoubleCheckVerifier, boolean defaultDoubleCheck, boolean supportsStreaming) {
            this.hasDoubleCheckVerifier = hasDoubleCheckVerifier;
            this.defaultDoubleCheck = defaultDoubleCheck;
            this.supportsStreaming = supportsStreaming;
        }

        public boolean hasDoubleCheckVerifier() {
            return hasDoubleCheckVerifier;
        }

        public boolean defaultDoubleCheck() {
            return defaultDoubleCheck;
        }

        public boolean supportsStreaming() {
            return supportsStreaming;
        }
    }

    public enum DoubleCheckMinSeverity {
        AUTO,
        MILD,
        MODERATE,
        SEVERE;

        public FlagSeverity resolve(Profile profile) {
            return switch (this) {
                case AUTO -> profile == Profile.ENGLISH ? FlagSeverity.MILD : FlagSeverity.MODERATE;
                case MILD -> FlagSeverity.MILD;
                case MODERATE -> FlagSeverity.MODERATE;
                case SEVERE -> FlagSeverity.SEVERE;
            };
        }
    }

    public EngineConfig {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(modelsDir, "modelsDir");
        Objects.requireNonNull(sileroVad, "sileroVad");
        doubleCheckMinSeverity = doubleCheckMinSeverity == null ? DoubleCheckMinSeverity.AUTO : doubleCheckMinSeverity;
    }

    public EngineConfig(
            Profile profile,
            int threads,
            int maxMemoryMb,
            String modelsDir,
            boolean autoDownload,
            int nicePriority,
            boolean doubleCheckEnabled,
            boolean requireConfirmation,
            SileroVadConfig sileroVad) {
        this(profile, threads, maxMemoryMb, modelsDir, autoDownload, nicePriority, doubleCheckEnabled,
                requireConfirmation, sileroVad, false, DoubleCheckMinSeverity.AUTO);
    }

    public boolean doubleCheckActive() {
        if (!doubleCheckEnabled || !profile.hasDoubleCheckVerifier()) {
            return false;
        }
        return profile.defaultDoubleCheck() || doubleCheckAccurateProfile;
    }

    public FlagSeverity effectiveDoubleCheckMinSeverity() {
        return doubleCheckMinSeverity.resolve(profile);
    }
}
