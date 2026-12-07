package dev.voicewarden.plugin.mute;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.Nullable;

public interface MuteMirror {

    String LUCKPERMS_PLUGIN = "LuckPerms";

    MuteMirror NONE = new MuteMirror() {
        @Override
        public CompletableFuture<Void> applyAsync(UUID playerId, @Nullable Duration duration) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> removeAsync(UUID playerId) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean isAvailable() {
            return false;
        }
    };

    CompletableFuture<Void> applyAsync(UUID playerId, @Nullable Duration duration);

    CompletableFuture<Void> removeAsync(UUID playerId);

    boolean isAvailable();

    static MuteMirror detectLuckPerms() {
        if (Bukkit.getPluginManager().isPluginEnabled(LUCKPERMS_PLUGIN)) {
            return LuckPermsBridge.create();
        }
        return NONE;
    }
}
