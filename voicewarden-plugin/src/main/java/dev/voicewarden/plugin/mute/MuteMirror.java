package dev.voicewarden.plugin.mute;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.Nullable;

public interface MuteMirror {

    String LUCKPERMS_PLUGIN = "LuckPerms";

    enum Target {
        SVC,
        PLASMOVOICE
    }

    enum Outcome {
        ENFORCED,
        FALLBACK_NATIVE
    }

    MuteMirror NONE = new MuteMirror() {
        @Override
        public CompletableFuture<Outcome> applyAsync(UUID playerId, String ownerId, @Nullable Instant expiresAt, Set<Target> targets) {
            return CompletableFuture.completedFuture(Outcome.FALLBACK_NATIVE);
        }

        @Override
        public CompletableFuture<Void> removeAsync(UUID playerId) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> removeOwnedByServerAsync(UUID playerId, String ownerId) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean isAvailable() {
            return false;
        }
    };

    CompletableFuture<Outcome> applyAsync(UUID playerId, String ownerId, @Nullable Instant expiresAt, Set<Target> targets);

    CompletableFuture<Void> removeAsync(UUID playerId);

    CompletableFuture<Void> removeOwnedByServerAsync(UUID playerId, String ownerId);

    boolean isAvailable();

    static MuteMirror detectLuckPerms() {
        if (Bukkit.getPluginManager().isPluginEnabled(LUCKPERMS_PLUGIN)) {
            return LuckPermsBridge.create();
        }
        return NONE;
    }
}
