package dev.voicewarden.plugin.voice;

import dev.voicewarden.core.config.TranscriptConfig;
import dev.voicewarden.core.moderation.ConversationLine;
import dev.voicewarden.core.moderation.TranscriptBuffer;
import dev.voicewarden.plugin.scheduler.TaskScheduler;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

public final class SpeakerContextTracker {

    public static final long REFRESH_TICKS = 20L;
    private static final int MAX_SPANS_PER_PLAYER = 1024;
    private static final double COALESCE_DISTANCE_SQUARED = 1.0;
    private static final long MAX_COALESCE_GAP_MS = 5_000L;
    private static final long MAX_LOCATION_FRESHNESS_MS = 10_000L;

    public record SpeakerLocation(
            @Nullable UUID worldId,
            double x,
            double y,
            double z,
            @Nullable UUID groupId,
            @Nullable String playerName,
            long updatedAtMs) {

        boolean hasPosition() {
            return worldId != null;
        }

        SpeakerLocation withGroup(@Nullable UUID group, long now) {
            return new SpeakerLocation(worldId, x, y, z, group, playerName, now);
        }

        SpeakerLocation withPosition(String name, UUID world, double newX, double newY, double newZ, long now) {
            return new SpeakerLocation(world, newX, newY, newZ, groupId, name, now);
        }
    }

    private record LocationSpan(
            @Nullable UUID worldId,
            double x,
            double y,
            double z,
            @Nullable UUID groupId,
            @Nullable String playerName,
            long startMs,
            long endMs,
            boolean closed,
            long closedAtMs) {

        boolean hasPosition() {
            return worldId != null;
        }

        boolean canCoalesce(SpeakerLocation next) {
            if (closed) {
                return false;
            }
            if (next.updatedAtMs() < endMs || next.updatedAtMs() - endMs > MAX_COALESCE_GAP_MS) {
                return false;
            }
            if (!Objects.equals(worldId, next.worldId()) || !Objects.equals(groupId, next.groupId())) {
                return false;
            }
            if (worldId == null) {
                return true;
            }
            double dx = x - next.x();
            double dy = y - next.y();
            double dz = z - next.z();
            return dx * dx + dy * dy + dz * dz <= COALESCE_DISTANCE_SQUARED;
        }

        LocationSpan extendedTo(SpeakerLocation next) {
            String resolvedName = next.playerName() != null ? next.playerName() : playerName;
            return new LocationSpan(worldId, x, y, z, groupId, resolvedName, startMs,
                    Math.max(endMs, next.updatedAtMs()), false, 0L);
        }

        LocationSpan close(long disconnectMs) {
            long effectiveClose = Math.max(endMs, disconnectMs);
            return closed ? this : new LocationSpan(worldId, x, y, z, groupId, playerName, startMs, endMs, true, effectiveClose);
        }

        static LocationSpan of(SpeakerLocation location) {
            long ts = location.updatedAtMs();
            return new LocationSpan(location.worldId(), location.x(), location.y(), location.z(),
                    location.groupId(), location.playerName(), ts, ts, false, 0L);
        }
    }

    private static final SpeakerLocation UNKNOWN = new SpeakerLocation(null, 0, 0, 0, null, null, 0L);

    private final TranscriptBuffer transcripts;
    private final Clock clock;
    private final Map<UUID, SpeakerLocation> speakers = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<LocationSpan>> history = new ConcurrentHashMap<>();
    private volatile TranscriptConfig config;

    public SpeakerContextTracker(TranscriptBuffer transcripts, TranscriptConfig config, Clock clock) {
        this.transcripts = Objects.requireNonNull(transcripts, "transcripts");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void updateConfig(TranscriptConfig next) {
        this.config = Objects.requireNonNull(next, "next");
    }

    public void observeGroup(UUID playerId, @Nullable UUID groupId) {
        SpeakerLocation current = speakers.get(playerId);
        if (current != null && Objects.equals(current.groupId(), groupId)) {
            return;
        }
        long now = clock.millis();
        SpeakerLocation updated = speakers.compute(playerId,
                (id, existing) -> (existing == null ? UNKNOWN : existing).withGroup(groupId, now));
        recordHistory(playerId, updated);
    }

    public void updatePosition(UUID playerId, String playerName, UUID worldId, double x, double y, double z) {
        Objects.requireNonNull(playerName, "playerName");
        Objects.requireNonNull(worldId, "worldId");
        long now = clock.millis();
        SpeakerLocation updated = speakers.compute(playerId, (id, existing) ->
                (existing == null ? UNKNOWN : existing).withPosition(playerName, worldId, x, y, z, now));
        recordHistory(playerId, updated);
    }

    public void capture(Player player) {
        Location location = player.getLocation();
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        updatePosition(player.getUniqueId(), player.getName(), world.getUID(), location.getX(), location.getY(), location.getZ());
    }

    public void refresh(Collection<? extends Player> online, TaskScheduler scheduler) {
        if (!config.contextEnabled()) {
            return;
        }
        for (Player player : online) {
            scheduler.runForEntity(player, () -> capture(player));
        }
    }

    public void forget(UUID playerId) {
        speakers.remove(playerId);
        long disconnectMs = clock.millis();
        history.computeIfPresent(playerId, (id, deque) -> {
            synchronized (deque) {
                LocationSpan last = deque.peekLast();
                if (last != null && !last.closed()) {
                    deque.removeLast();
                    deque.addLast(last.close(disconnectMs));
                }
                return deque.isEmpty() ? null : deque;
            }
        });
    }

    public void prune(Instant now) {
        long cutoffMs = now.toEpochMilli() - retentionMillis(config);
        for (UUID playerId : history.keySet()) {
            history.computeIfPresent(playerId, (id, deque) -> {
                synchronized (deque) {
                    evictExpired(deque, cutoffMs);
                    return deque.isEmpty() ? null : deque;
                }
            });
        }
    }

    public Map<UUID, String> peersOf(UUID subjectId, Instant now) {
        TranscriptConfig current = config;
        SpeakerLocation subject = speakers.get(subjectId);
        if (!current.contextEnabled() || subject == null) {
            return Map.of();
        }
        long freshAfter = now.toEpochMilli() - Duration.ofSeconds(current.contextWindowSeconds()).toMillis();
        if (subject.updatedAtMs() < freshAfter) {
            return Map.of();
        }
        double radiusSquared = (double) current.contextRadiusBlocks() * current.contextRadiusBlocks();
        Map<UUID, String> peers = new HashMap<>();
        for (Map.Entry<UUID, SpeakerLocation> entry : speakers.entrySet()) {
            SpeakerLocation peer = entry.getValue();
            if (entry.getKey().equals(subjectId) || peer.updatedAtMs() < freshAfter) {
                continue;
            }
            if (sameGroup(subject, peer) || within(subject, peer, radiusSquared)) {
                peers.put(entry.getKey(), peer.playerName() != null ? peer.playerName() : entry.getKey().toString().substring(0, 8));
            }
        }
        return peers;
    }

    public List<ConversationLine> conversation(UUID subjectId, Instant from, Instant to) {
        TranscriptConfig current = config;
        if (!current.contextEnabled() || to.isBefore(from)) {
            return List.of();
        }
        long freshnessMs = freshnessMillis(current);
        long minMs = from.toEpochMilli() - freshnessMs;
        long maxMs = to.toEpochMilli();
        List<LocationSpan> subjectSpans = snapshotHistory(subjectId, minMs, maxMs);
        if (subjectSpans.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<LocationSpan>> peerHistory = new HashMap<>();
        Map<UUID, String> peerNames = new HashMap<>();
        for (UUID peerId : history.keySet()) {
            if (peerId.equals(subjectId)) {
                continue;
            }
            List<LocationSpan> spans = snapshotHistory(peerId, minMs, maxMs);
            if (spans.isEmpty()) {
                continue;
            }
            peerHistory.put(peerId, spans);
            peerNames.put(peerId, resolveName(peerId, spans));
        }
        if (peerNames.isEmpty()) {
            return List.of();
        }
        double radiusSquared = (double) current.contextRadiusBlocks() * current.contextRadiusBlocks();
        return transcripts.conversation(peerNames, from, to, current.contextLines(), line -> {
            List<LocationSpan> peerSpans = peerHistory.get(line.playerId());
            if (peerSpans == null) {
                return false;
            }
            long atMs = line.timestamp().toEpochMilli();
            LocationSpan subjectAt = spanAt(subjectSpans, atMs, freshnessMs);
            LocationSpan peerAt = spanAt(peerSpans, atMs, freshnessMs);
            return subjectAt != null && peerAt != null
                    && (sameGroup(subjectAt, peerAt) || within(subjectAt, peerAt, radiusSquared));
        });
    }

    public List<ConversationLine> recentConversation(UUID subjectId, Instant detectedAt, Instant now) {
        Instant from = detectedAt.minusSeconds(config.contextWindowSeconds());
        return conversation(subjectId, from, now.isBefore(detectedAt) ? detectedAt : now);
    }

    private void recordHistory(UUID playerId, SpeakerLocation location) {
        long cutoffMs = location.updatedAtMs() - retentionMillis(config);
        history.compute(playerId, (id, existing) -> {
            Deque<LocationSpan> deque = existing != null ? existing : new ArrayDeque<>();
            synchronized (deque) {
                LocationSpan last = deque.peekLast();
                if (last != null && last.canCoalesce(location) && location.updatedAtMs() >= last.endMs()) {
                    deque.removeLast();
                    deque.addLast(last.extendedTo(location));
                } else {
                    deque.addLast(LocationSpan.of(location));
                    while (deque.size() > MAX_SPANS_PER_PLAYER) {
                        deque.pollFirst();
                    }
                }
                evictExpired(deque, cutoffMs);
            }
            return deque;
        });
    }

    private List<LocationSpan> snapshotHistory(UUID playerId, long minMs, long maxMs) {
        Deque<LocationSpan> deque = history.get(playerId);
        if (deque == null) {
            return List.of();
        }
        List<LocationSpan> out = new ArrayList<>();
        long prevStart = Long.MIN_VALUE;
        boolean sorted = true;
        synchronized (deque) {
            for (LocationSpan span : deque) {
                if (span.endMs() >= minMs && span.startMs() <= maxMs) {
                    if (span.startMs() < prevStart) {
                        sorted = false;
                    }
                    prevStart = span.startMs();
                    out.add(span);
                }
            }
        }
        if (!sorted) {
            out.sort(Comparator.comparingLong(LocationSpan::startMs));
        }
        return out;
    }

    private String resolveName(UUID playerId, List<LocationSpan> spans) {
        SpeakerLocation current = speakers.get(playerId);
        if (current != null && current.playerName() != null) {
            return current.playerName();
        }
        for (int i = spans.size() - 1; i >= 0; i--) {
            String name = spans.get(i).playerName();
            if (name != null) {
                return name;
            }
        }
        return playerId.toString().substring(0, 8);
    }

    private static @Nullable LocationSpan spanAt(List<LocationSpan> spans, long timestampMs, long freshnessMs) {
        int lo = 0;
        int hi = spans.size() - 1;
        int candidateIdx = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (spans.get(mid).startMs() <= timestampMs) {
                candidateIdx = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (candidateIdx < 0) {
            return null;
        }
        LocationSpan candidate = spans.get(candidateIdx);
        long freshUntil = candidate.endMs() + freshnessMs;
        long upperBound = candidate.closed() ? Math.min(candidate.closedAtMs(), freshUntil) : freshUntil;
        return timestampMs <= upperBound ? candidate : null;
    }

    private static long freshnessMillis(TranscriptConfig current) {
        long windowMs = Duration.ofSeconds(current.contextWindowSeconds()).toMillis();
        return Math.min(windowMs, MAX_LOCATION_FRESHNESS_MS);
    }

    private static long retentionMillis(TranscriptConfig current) {
        long seconds = Math.max(current.retentionSeconds(), current.contextWindowSeconds());
        return Duration.ofSeconds(seconds).toMillis();
    }

    private static void evictExpired(Deque<LocationSpan> deque, long cutoffMs) {
        while (!deque.isEmpty() && deque.peekFirst().endMs() < cutoffMs) {
            deque.pollFirst();
        }
    }

    private static boolean sameGroup(SpeakerLocation subject, SpeakerLocation peer) {
        return subject.groupId() != null && subject.groupId().equals(peer.groupId());
    }

    private static boolean sameGroup(LocationSpan subject, LocationSpan peer) {
        return subject.groupId() != null && subject.groupId().equals(peer.groupId());
    }

    private static boolean within(SpeakerLocation subject, SpeakerLocation peer, double radiusSquared) {
        if (!subject.hasPosition() || !subject.worldId().equals(peer.worldId())) {
            return false;
        }
        double dx = subject.x() - peer.x();
        double dy = subject.y() - peer.y();
        double dz = subject.z() - peer.z();
        return dx * dx + dy * dy + dz * dz <= radiusSquared;
    }

    private static boolean within(LocationSpan subject, LocationSpan peer, double radiusSquared) {
        if (!subject.hasPosition() || !subject.worldId().equals(peer.worldId())) {
            return false;
        }
        double dx = subject.x() - peer.x();
        double dy = subject.y() - peer.y();
        double dz = subject.z() - peer.z();
        return dx * dx + dy * dy + dz * dz <= radiusSquared;
    }
}
