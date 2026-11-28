package dev.voicewarden.engine;

import java.util.Locale;
import java.util.Objects;

public record AudioTaggingSettings(boolean enabled, Model model) {

    public enum Model {
        TINY(ModelArtifact.sherpaAudioTaggingRelease(
                "sherpa-onnx-ced-tiny-audio-tagging-2024-04-19",
                "84baf315b57d61aa69480c4fee878dab54cbc7be3e877db334e65d8b087e23c3")),
        MINI(ModelArtifact.sherpaAudioTaggingRelease(
                "sherpa-onnx-ced-mini-audio-tagging-2024-04-19",
                "bec8bfa0af2c20ec3a9e7c6dd6c92d0fb6e96d6b25370ebe7a48e7283a60a02c"));

        private final ModelArtifact artifact;

        Model(ModelArtifact artifact) {
            this.artifact = artifact;
        }

        public ModelArtifact artifact() {
            return artifact;
        }

        public static Model parse(String value) {
            if (value == null || value.isBlank()) {
                return TINY;
            }
            String key = value.trim().toUpperCase(Locale.ROOT);
            return switch (key) {
                case "TINY", "CED_TINY", "CED-TINY" -> TINY;
                case "MINI", "CED_MINI", "CED-MINI" -> MINI;
                default -> throw new IllegalArgumentException(
                        "Unknown audio tagging model '" + value + "'. Valid models: TINY, MINI");
            };
        }
    }

    public static final AudioTaggingSettings DEFAULTS = new AudioTaggingSettings(true, Model.TINY);
    public static final AudioTaggingSettings DISABLED = new AudioTaggingSettings(false, Model.TINY);

    public AudioTaggingSettings {
        Objects.requireNonNull(model, "model");
    }
}
