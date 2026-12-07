package dev.voicewarden.plugin.scheduler;

@FunctionalInterface
public interface TaskHandle {

    TaskHandle NONE = () -> {
    };

    void cancel();
}
