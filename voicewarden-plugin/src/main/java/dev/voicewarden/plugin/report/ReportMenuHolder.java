package dev.voicewarden.plugin.report;

import dev.voicewarden.plugin.mute.KnownPlayer;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class ReportMenuHolder implements InventoryHolder {

    public enum Stage {
        PICK_TARGET,
        PICK_WINDOW
    }

    private final Stage stage;
    private final @Nullable KnownPlayer target;
    private final List<KnownPlayer> targets;
    private final List<Integer> windows;
    private Inventory inventory;

    private ReportMenuHolder(Stage stage, @Nullable KnownPlayer target, List<KnownPlayer> targets, List<Integer> windows) {
        this.stage = stage;
        this.target = target;
        this.targets = List.copyOf(targets);
        this.windows = List.copyOf(windows);
    }

    public static ReportMenuHolder targets(List<KnownPlayer> targets) {
        return new ReportMenuHolder(Stage.PICK_TARGET, null, targets, List.of());
    }

    public static ReportMenuHolder windows(KnownPlayer target, List<Integer> windows) {
        return new ReportMenuHolder(Stage.PICK_WINDOW, Objects.requireNonNull(target, "target"), List.of(), windows);
    }

    void attach(Inventory created) {
        this.inventory = created;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }

    public Stage stage() {
        return stage;
    }

    public Optional<KnownPlayer> target() {
        return Optional.ofNullable(target);
    }

    public Optional<KnownPlayer> targetAt(int slot) {
        return slot >= 0 && slot < targets.size() ? Optional.of(targets.get(slot)) : Optional.empty();
    }

    public Optional<Integer> minutesAt(int slot) {
        return slot >= 0 && slot < windows.size() ? Optional.of(windows.get(slot)) : Optional.empty();
    }

    public List<KnownPlayer> targets() {
        return targets;
    }
}
