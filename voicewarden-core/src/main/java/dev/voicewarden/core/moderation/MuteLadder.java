package dev.voicewarden.core.moderation;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class MuteLadder {

    private final MuteLadderSettings settings;

    public MuteLadder(MuteLadderSettings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    public MuteLadderSettings settings() {
        return settings;
    }

    public MuteLadderSettings.Scope scope() {
        return settings.scope();
    }

    public Instant ladderWindowStart(Instant now) {
        return now.minus(settings.resetAfter());
    }

    public Instant ladderWindowStart(ViolationCategory category, Instant now) {
        return now.minus(settings.forCategory(category).resetAfter());
    }

    public Duration durationFor(int priorMutes) {
        return resolveDuration(null, priorMutes).orElse(settings.fallbackDuration());
    }

    public Optional<Duration> resolveDuration(ViolationCategory category, int priorMutes) {
        MuteLadderSettings effective = settings.forCategory(category);
        if (!effective.enabled() || effective.tiers().isEmpty()) {
            return Optional.of(effective.fallbackDuration());
        }
        int tier = Math.max(0, priorMutes) + 1;
        Map.Entry<Integer, Optional<Duration>> entry = effective.tiers().floorEntry(tier);
        Optional<Duration> selected = entry != null ? entry.getValue() : effective.tiers().firstEntry().getValue();
        Duration max = effective.maxTierDuration();
        if (max == null) {
            return selected;
        }
        if (selected.isEmpty()) {
            return Optional.of(max);
        }
        return Optional.of(selected.get().compareTo(max) > 0 ? max : selected.get());
    }
}
