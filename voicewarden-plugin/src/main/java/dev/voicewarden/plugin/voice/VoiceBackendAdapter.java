package dev.voicewarden.plugin.voice;

public interface VoiceBackendAdapter {

    String name();

    void register();

    void unregister();

    default void close() {
        unregister();
    }
}
