package dev.voicewarden.core.moderation;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

public record MuteLadderSettings(
        boolean enabled,
        Scope scope,
        NavigableMap<Integer, Optional<Duration>> tiers,
        Duration maxTierDuration,
        Duration resetAfter,
        Duration fallbackDuration,
        Map<ViolationCategory, Override> overrides) {

    public enum Scope {
        CATEGORY,
        SHARED
    }

    public record Override(
            Boolean enabled,
            NavigableMap<Integer, Optional<Duration>> tiers,
            boolean maxTierDurationSet,
            Duration maxTierDuration,
            Duration resetAfter,
            Duration fallbackDuration) {

        public Override {
            if (tiers != null) {
                tiers = sanitizeTiers(tiers);
            }
            if (maxTierDuration != null) {
                requirePositive(maxTierDuration, "maxTierDuration");
            }
            if (resetAfter != null) {
                requirePositive(resetAfter, "resetAfter");
            }
            if (fallbackDuration != null) {
                requirePositive(fallbackDuration, "fallbackDuration");
            }
        }
    }

    public MuteLadderSettings(
            boolean enabled,
            NavigableMap<Integer, Duration> tiers,
            Duration maxTierDuration,
            Duration resetAfter,
            Duration fallbackDuration) {
        this(enabled, Scope.SHARED, toOptionalTiers(Objects.requireNonNull(tiers, "tiers")),
                Objects.requireNonNull(maxTierDuration, "maxTierDuration"), resetAfter, fallbackDuration, Map.of());
    }

    public MuteLadderSettings {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(tiers, "tiers");
        Objects.requireNonNull(resetAfter, "resetAfter");
        Objects.requireNonNull(fallbackDuration, "fallbackDuration");
        Objects.requireNonNull(overrides, "overrides");
        tiers = sanitizeTiers(tiers);
        if (maxTierDuration != null) {
            requirePositive(maxTierDuration, "maxTierDuration");
        }
        requirePositive(resetAfter, "resetAfter");
        requirePositive(fallbackDuration, "fallbackDuration");
        if (overrides.isEmpty()) {
            overrides = Map.of();
        } else {
            EnumMap<ViolationCategory, Override> copy = new EnumMap<>(ViolationCategory.class);
            copy.putAll(overrides);
            overrides = Collections.unmodifiableMap(copy);
        }
    }

    public Instant ladderWindowStart(ViolationCategory category, Instant now) {
        return now.minus(forCategory(category).resetAfter());
    }

    public Optional<Duration> resolveDuration(ViolationCategory category, int priorMutes) {
        MuteLadderSettings effective = forCategory(category);
        if (!effective.enabled() || effective.tiers().isEmpty()) {
            return Optional.of(effective.fallbackDuration());
        }
        Map.Entry<Integer, Optional<Duration>> entry = effective.tiers().floorEntry(Math.max(0, priorMutes) + 1);
        Optional<Duration> selected = entry != null ? entry.getValue() : effective.tiers().firstEntry().getValue();
        Duration max = effective.maxTierDuration();
        if (max == null) {
            return selected;
        }
        return Optional.of(selected.isEmpty() || selected.get().compareTo(max) > 0 ? max : selected.get());
    }

    public MuteLadderSettings forCategory(ViolationCategory category) {
        Override override = category == null ? null : overrides.get(category);
        if (override == null) {
            return this;
        }
        boolean effectiveEnabled = override.enabled() != null ? override.enabled() : enabled;
        NavigableMap<Integer, Optional<Duration>> effectiveTiers = override.tiers() != null ? override.tiers() : tiers;
        Duration effectiveMax = override.maxTierDurationSet() ? override.maxTierDuration() : maxTierDuration;
        Duration effectiveReset = override.resetAfter() != null ? override.resetAfter() : resetAfter;
        Duration effectiveFallback = override.fallbackDuration() != null ? override.fallbackDuration() : fallbackDuration;
        return new MuteLadderSettings(effectiveEnabled, scope, effectiveTiers, effectiveMax, effectiveReset, effectiveFallback, Map.of());
    }

    public static NavigableMap<Integer, Optional<Duration>> toOptionalTiers(Map<Integer, Duration> finiteTiers) {
        TreeMap<Integer, Optional<Duration>> copy = new TreeMap<>();
        for (Map.Entry<Integer, Duration> entry : finiteTiers.entrySet()) {
            if (entry.getKey() >= 1 && entry.getValue() != null && entry.getValue().isPositive()) {
                copy.put(entry.getKey(), Optional.of(entry.getValue()));
            }
        }
        return Collections.unmodifiableNavigableMap(copy);
    }

    private static NavigableMap<Integer, Optional<Duration>> sanitizeTiers(Map<Integer, Optional<Duration>> input) {
        TreeMap<Integer, Optional<Duration>> copy = new TreeMap<>();
        for (Map.Entry<Integer, Optional<Duration>> entry : input.entrySet()) {
            if (entry.getKey() >= 1 && entry.getValue() != null) {
                Optional<Duration> duration = entry.getValue();
                if (duration.isEmpty() || duration.get().isPositive()) {
                    copy.put(entry.getKey(), duration);
                }
            }
        }
        return Collections.unmodifiableNavigableMap(copy);
    }

    private static void requirePositive(Duration duration, String name) {
        if (!duration.isPositive()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
