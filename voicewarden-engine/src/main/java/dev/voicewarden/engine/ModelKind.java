package dev.voicewarden.engine;

public enum ModelKind {
    ONLINE_TRANSDUCER,
    OFFLINE_TRANSDUCER,
    OFFLINE_MOONSHINE,
    OFFLINE_WHISPER,
    SILERO_VAD,
    AUDIO_TAGGING;

    public boolean streaming() {
        return this == ONLINE_TRANSDUCER;
    }
}
