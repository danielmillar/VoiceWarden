package dev.voicewarden.engine;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

public enum EngineProfile {
    ENGLISH(
            ModelArtifact.sherpaRelease(
                    "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06",
                    "c8676e5ff9ac2a85296e53ee0fd4d5fb1db6770e7a7647166eeafe349ade6834",
                    ModelKind.ONLINE_TRANSDUCER,
                    ""),
            ModelArtifact.sherpaRelease(
                    "sherpa-onnx-whisper-distil-small.en",
                    "1483a4ddd62ea2e892a366262740f4dd5e24fc6effecbdf277c5b2d34600f7f1",
                    ModelKind.OFFLINE_WHISPER,
                    ""),
            true,
            "en"),
    ENGLISH_ACCURATE(
            ModelArtifact.sherpaRelease(
                    "sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-non-streaming",
                    "99f63605b3a85a54c250c0869670a687b7d6598a47bf2421515e1f839a76e150",
                    ModelKind.OFFLINE_TRANSDUCER,
                    "nemo_transducer"),
            ModelArtifact.sherpaRelease(
                    "sherpa-onnx-whisper-distil-small.en",
                    "1483a4ddd62ea2e892a366262740f4dd5e24fc6effecbdf277c5b2d34600f7f1",
                    ModelKind.OFFLINE_WHISPER,
                    ""),
            false,
            "en"),
    MULTILANG(
            ModelArtifact.sherpaRelease(
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
                    "a2bc508667e1016024d4a335627c1f3d866a0b9e70a2279fed299b18e756e3d1",
                    ModelKind.OFFLINE_TRANSDUCER,
                    "nemo_transducer"),
            null,
            false,
            "auto"),
    MULTILANG_GLOBAL(
            ModelArtifact.sherpaRelease(
                    "sherpa-onnx-whisper-turbo",
                    "b11acbbcd660b44a8e0df33724feb5aaa709cf65668f2823d59f656312544f22",
                    ModelKind.OFFLINE_WHISPER,
                    ""),
            null,
            false,
            "auto");

    public static final EngineProfile DEFAULT = ENGLISH_ACCURATE;

    private final ModelArtifact primary;
    private final ModelArtifact verifier;
    private final boolean defaultDoubleCheck;
    private final String defaultLanguage;

    EngineProfile(ModelArtifact primary, ModelArtifact verifier, boolean defaultDoubleCheck, String defaultLanguage) {
        this.primary = primary;
        this.verifier = verifier;
        this.defaultDoubleCheck = defaultDoubleCheck;
        this.defaultLanguage = defaultLanguage;
    }

    public ModelArtifact primary() {
        return primary;
    }

    public Optional<ModelArtifact> verifier() {
        return Optional.ofNullable(verifier);
    }

    public boolean streaming() {
        return primary.kind().streaming();
    }

    public boolean defaultDoubleCheck() {
        return defaultDoubleCheck && verifier != null;
    }

    public String defaultLanguage() {
        return defaultLanguage;
    }

    public static EngineProfile parse(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT;
        }
        String key = value.trim().replace('-', '_').replace(' ', '_').toUpperCase(Locale.ROOT);
        for (EngineProfile profile : values()) {
            if (profile.name().equals(key)) {
                return profile;
            }
        }
        throw new IllegalArgumentException("Unknown engine profile '" + value + "'. Valid profiles: "
                + Arrays.stream(values()).map(Enum::name).collect(Collectors.joining(", ")));
    }
}
