package dev.voicewarden.plugin.voice;

public interface VoiceBackendAdapter {

    String name();

    void register();

    void unregister();

    default boolean isHooked() {
        return true;
    }

    default boolean requiresRestartToHook() {
        return false;
    }

    default boolean canActivateWithoutRestart() {
        return true;
    }

    default void onServerLoad() {
    }

    default void verifyStartupHook() {
    }

    default void onHookReady(Runnable callback) {
    }

    default void close() {
        unregister();
    }
}
