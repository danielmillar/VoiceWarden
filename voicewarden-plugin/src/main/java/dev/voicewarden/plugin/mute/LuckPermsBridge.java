package dev.voicewarden.plugin.mute;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.data.DataMutateResult;
import net.luckperms.api.model.data.NodeMap;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.types.MetaNode;
import net.luckperms.api.node.types.PermissionNode;
import org.jetbrains.annotations.Nullable;

final class LuckPermsBridge implements MuteMirror {

    static final String SPEAK_PERMISSION = "voicechat.speak";
    static final String PLASMO_PROXIMITY_PERMISSION = "pv.activation.proximity";
    static final String PLASMO_WILDCARD_PERMISSION = "pv.activation.*";
    static final String MUTED_PERMISSION = "voicewarden.muted";
    static final String MANAGED_META_KEY = "voicewarden-managed-mute";
    private static final String PERMANENT_TOKEN = "perm";
    private static final String DEFAULT_OWNER = "default";
    private static final long LEGACY_EXPIRY_TOLERANCE_SECONDS = 5L;

    enum ManagedNode {
        SVC_SPEAK("s", SPEAK_PERMISSION, false),
        PV_PROXIMITY("p", PLASMO_PROXIMITY_PERMISSION, false),
        PV_WILDCARD("w", PLASMO_WILDCARD_PERMISSION, false),
        MUTED("m", MUTED_PERMISSION, true);

        final String token;
        final String permission;
        final boolean value;

        ManagedNode(String token, String permission, boolean value) {
            this.token = token;
            this.permission = permission;
            this.value = value;
        }

        boolean isSpeakDeny() {
            return !value;
        }

        @Nullable
        static ManagedNode byToken(String token) {
            for (ManagedNode node : values()) {
                if (node.token.equals(token)) {
                    return node;
                }
            }
            return null;
        }
    }

    private record NodeSpec(ManagedNode node, @Nullable Long expiryEpochSecond) {
    }

    private record TrackedMute(@Nullable String ownerId, Set<ManagedNode> nodes, @Nullable Long expiryEpochSecond) {
    }

    private record ParsedMarker(MetaNode meta, @Nullable TrackedMute tracked) {
    }

    private final LuckPerms luckPerms;
    private final Clock clock;

    LuckPermsBridge(LuckPerms luckPerms, Clock clock) {
        this.luckPerms = Objects.requireNonNull(luckPerms, "luckPerms");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    static MuteMirror create() {
        return new LuckPermsBridge(LuckPermsProvider.get(), Clock.systemUTC());
    }

    @Override
    public CompletableFuture<Outcome> applyAsync(UUID playerId, String ownerId, @Nullable Instant expiresAt, Set<Target> targets) {
        String owner = sanitizeOwner(ownerId);
        Instant normalizedExpiry = normalizeExpiry(expiresAt);
        Set<Target> effectiveTargets = targets == null || targets.isEmpty() ? Set.of(Target.SVC) : targets;
        AtomicReference<Outcome> outcome = new AtomicReference<>(Outcome.ENFORCED);
        return luckPerms.getUserManager().modifyUser(playerId, user -> {
            NodeMap data = user.data();
            Set<NodeSpec> otherOwned = removeOwnedNodesForServer(data, owner, false);
            if (normalizedExpiry != null && !normalizedExpiry.isAfter(clock.instant())) {
                return;
            }
            Long expectedExpiry = normalizedExpiry == null ? null : normalizedExpiry.getEpochSecond();
            List<ManagedNode> owned = new ArrayList<>();
            boolean fullyEnforced = true;
            for (ManagedNode managed : desiredNodes(effectiveTargets)) {
                ApplyStatus status = applyManagedNode(data, managed, normalizedExpiry, expectedExpiry, otherOwned);
                if (status.ownedByThisServer()) {
                    owned.add(managed);
                }
                if (managed.isSpeakDeny() && !status.enforced()) {
                    fullyEnforced = false;
                }
            }
            if (!owned.isEmpty()) {
                data.add(metaNode(encodeTracked(owner, owned, expectedExpiry), normalizedExpiry));
            }
            outcome.set(fullyEnforced ? Outcome.ENFORCED : Outcome.FALLBACK_NATIVE);
        }).thenApply(ignored -> outcome.get());
    }

    @Override
    public CompletableFuture<Void> removeAsync(UUID playerId) {
        return luckPerms.getUserManager().modifyUser(playerId, user -> removeAllOwnedNodes(user.data()));
    }

    @Override
    public CompletableFuture<Void> removeOwnedByServerAsync(UUID playerId, String ownerId) {
        String owner = sanitizeOwner(ownerId);
        return luckPerms.getUserManager().modifyUser(playerId, user -> removeOwnedNodesForServer(user.data(), owner, true));
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    private record ApplyStatus(boolean enforced, boolean ownedByThisServer) {
    }

    private ApplyStatus applyManagedNode(
            NodeMap data,
            ManagedNode managed,
            @Nullable Instant normalizedExpiry,
            @Nullable Long expectedExpiry,
            Set<NodeSpec> otherOwned) {
        boolean hasContextualGrant = false;
        boolean hasCoveringDeny = false;
        boolean hasCollision = false;
        boolean sharedExactOther = false;
        boolean wantTemporary = normalizedExpiry != null;

        for (Node node : data.toCollection()) {
            if (!(node instanceof PermissionNode permission) || !managed.permission.equals(permission.getPermission())) {
                continue;
            }
            if (!permission.getContexts().isEmpty()) {
                if (managed.isSpeakDeny() && permission.getValue()) {
                    hasContextualGrant = true;
                }
                continue;
            }
            Long existingExpiry = expiryEpochSecond(permission);
            boolean ownedByOther = permission.getValue() == managed.value
                    && otherOwned.contains(new NodeSpec(managed, existingExpiry));
            if (permission.getValue() != managed.value) {
                hasCollision = true;
                continue;
            }
            boolean existingCovers = covers(existingExpiry, expectedExpiry);
            if (ownedByOther && Objects.equals(existingExpiry, expectedExpiry)) {
                sharedExactOther = true;
                hasCoveringDeny = true;
                continue;
            }
            if (permission.hasExpiry() == wantTemporary) {
                if (existingCovers) {
                    hasCoveringDeny = true;
                } else {
                    hasCollision = true;
                }
            } else if (existingCovers) {
                hasCoveringDeny = true;
            }
        }

        if (sharedExactOther) {
            return new ApplyStatus(!hasContextualGrant && !hasCollision, true);
        }
        if (hasCollision) {
            return new ApplyStatus(false, false);
        }
        if (hasCoveringDeny) {
            return new ApplyStatus(!hasContextualGrant, false);
        }
        DataMutateResult result = data.add(permissionNode(managed, normalizedExpiry));
        if (result.wasSuccessful()) {
            return new ApplyStatus(!hasContextualGrant, true);
        }
        return new ApplyStatus(false, false);
    }

    private static boolean covers(@Nullable Long existingExpiry, @Nullable Long requiredExpiry) {
        if (existingExpiry == null) {
            return true;
        }
        if (requiredExpiry == null) {
            return false;
        }
        return existingExpiry >= requiredExpiry;
    }

    private static List<ManagedNode> desiredNodes(Set<Target> targets) {
        List<ManagedNode> nodes = new ArrayList<>(4);
        if (targets.contains(Target.SVC)) {
            nodes.add(ManagedNode.SVC_SPEAK);
        }
        if (targets.contains(Target.PLASMOVOICE)) {
            nodes.add(ManagedNode.PV_PROXIMITY);
            nodes.add(ManagedNode.PV_WILDCARD);
        }
        nodes.add(ManagedNode.MUTED);
        return nodes;
    }

    private static void removeAllOwnedNodes(NodeMap data) {
        List<ParsedMarker> markers = readMarkers(data);
        if (!markers.isEmpty()) {
            for (ParsedMarker marker : markers) {
                if (marker.tracked() != null) {
                    for (ManagedNode managed : marker.tracked().nodes()) {
                        data.clear(node -> matchesManaged(node, managed, marker.tracked().expiryEpochSecond()));
                    }
                }
                data.remove(marker.meta());
            }
            return;
        }
        removeLegacySvcPair(data);
    }

    private static Set<NodeSpec> removeOwnedNodesForServer(NodeMap data, String ownerId, boolean allowLegacy) {
        List<ParsedMarker> markers = readMarkers(data);
        if (markers.isEmpty()) {
            if (allowLegacy) {
                removeLegacySvcPair(data);
            }
            return Set.of();
        }
        List<ParsedMarker> mine = new ArrayList<>();
        Set<NodeSpec> otherOwned = new HashSet<>();
        for (ParsedMarker marker : markers) {
            TrackedMute tracked = marker.tracked();
            if (tracked == null || tracked.ownerId() == null || ownerId.equals(tracked.ownerId())) {
                mine.add(marker);
            } else {
                for (ManagedNode node : tracked.nodes()) {
                    otherOwned.add(new NodeSpec(node, tracked.expiryEpochSecond()));
                }
            }
        }
        for (ParsedMarker marker : mine) {
            if (marker.tracked() != null) {
                for (ManagedNode managed : marker.tracked().nodes()) {
                    NodeSpec spec = new NodeSpec(managed, marker.tracked().expiryEpochSecond());
                    if (!otherOwned.contains(spec)) {
                        data.clear(node -> matchesManaged(node, managed, spec.expiryEpochSecond()));
                    }
                }
            }
            data.remove(marker.meta());
        }
        return otherOwned;
    }

    private static List<ParsedMarker> readMarkers(NodeMap data) {
        List<ParsedMarker> markers = new ArrayList<>();
        for (Node node : data.toCollection()) {
            if (node instanceof MetaNode meta
                    && MANAGED_META_KEY.equals(meta.getMetaKey())
                    && meta.getContexts().isEmpty()) {
                markers.add(new ParsedMarker(meta, decodeTracked(meta.getMetaValue())));
            }
        }
        return markers;
    }

    private static void removeLegacySvcPair(NodeMap data) {
        List<PermissionNode> legacyMutedMarkers = new ArrayList<>();
        for (Node node : data.toCollection()) {
            if (node instanceof PermissionNode permission
                    && MUTED_PERMISSION.equals(permission.getPermission())
                    && permission.getValue()
                    && permission.getContexts().isEmpty()) {
                legacyMutedMarkers.add(permission);
            }
        }
        if (legacyMutedMarkers.isEmpty()) {
            return;
        }
        for (PermissionNode marker : legacyMutedMarkers) {
            Long markerExpiry = expiryEpochSecond(marker);
            boolean hasPairedSpeakDeny = false;
            for (Node node : data.toCollection()) {
                if (matchesLegacySvcSpeakDeny(node, markerExpiry)) {
                    hasPairedSpeakDeny = true;
                    break;
                }
            }
            if (hasPairedSpeakDeny) {
                data.remove(marker);
                data.clear(node -> matchesLegacySvcSpeakDeny(node, markerExpiry));
            }
        }
    }

    private static boolean matchesLegacySvcSpeakDeny(Node node, @Nullable Long markerExpiry) {
        if (!(node instanceof PermissionNode permission)
                || permission.getValue()
                || !permission.getContexts().isEmpty()
                || !SPEAK_PERMISSION.equals(permission.getPermission())) {
            return false;
        }
        Long nodeExpiry = expiryEpochSecond(permission);
        if (markerExpiry == null) {
            return nodeExpiry == null;
        }
        return nodeExpiry != null && Math.abs(nodeExpiry - markerExpiry) <= LEGACY_EXPIRY_TOLERANCE_SECONDS;
    }

    private static boolean matchesManaged(Node node, ManagedNode managed, @Nullable Long expectedExpiry) {
        if (!(node instanceof PermissionNode permission)) {
            return false;
        }
        if (!managed.permission.equals(permission.getPermission())
                || permission.getValue() != managed.value
                || !permission.getContexts().isEmpty()) {
            return false;
        }
        Long actualExpiry = expiryEpochSecond(permission);
        return Objects.equals(expectedExpiry, actualExpiry);
    }

    @Nullable
    private static Long expiryEpochSecond(Node node) {
        if (!node.hasExpiry()) {
            return null;
        }
        Instant expiry = node.getExpiry();
        return expiry == null ? null : expiry.getEpochSecond();
    }

    @Nullable
    private static Instant normalizeExpiry(@Nullable Instant expiresAt) {
        if (expiresAt == null) {
            return null;
        }
        long epochSecond = expiresAt.getEpochSecond() + (expiresAt.getNano() > 0 ? 1L : 0L);
        return Instant.ofEpochSecond(epochSecond);
    }

    private static String sanitizeOwner(@Nullable String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return DEFAULT_OWNER;
        }
        String sanitized = ownerId.replaceAll("[^A-Za-z0-9_-]", "_");
        return sanitized.isEmpty() ? DEFAULT_OWNER : sanitized;
    }

    private static String encodeTracked(String ownerId, List<ManagedNode> owned, @Nullable Long expiryEpochSecond) {
        String tokens = owned.stream().map(node -> node.token).collect(Collectors.joining("+"));
        return ownerId + ":" + tokens + "@" + (expiryEpochSecond == null ? PERMANENT_TOKEN : Long.toString(expiryEpochSecond));
    }

    @Nullable
    private static TrackedMute decodeTracked(String encoded) {
        int at = encoded.indexOf('@');
        if (at <= 0 || at >= encoded.length() - 1) {
            return null;
        }
        String prefix = encoded.substring(0, at);
        String expiryPart = encoded.substring(at + 1);
        int colon = prefix.indexOf(':');
        String ownerId = null;
        String tokenPart = prefix;
        if (colon > 0 && colon < prefix.length() - 1) {
            ownerId = prefix.substring(0, colon);
            tokenPart = prefix.substring(colon + 1);
        }
        Long expiry;
        if (PERMANENT_TOKEN.equals(expiryPart)) {
            expiry = null;
        } else {
            try {
                expiry = Long.parseLong(expiryPart);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        Set<ManagedNode> parsed = EnumSet.noneOf(ManagedNode.class);
        for (String token : tokenPart.split("\\+")) {
            ManagedNode node = ManagedNode.byToken(token);
            if (node != null) {
                parsed.add(node);
            }
        }
        return parsed.isEmpty() ? null : new TrackedMute(ownerId, parsed, expiry);
    }

    private PermissionNode permissionNode(ManagedNode managed, @Nullable Instant expiresAt) {
        PermissionNode.Builder builder = luckPerms.getNodeBuilderRegistry()
                .forPermission()
                .permission(managed.permission)
                .value(managed.value);
        if (expiresAt != null) {
            builder.expiry(expiresAt);
        }
        return builder.build();
    }

    private MetaNode metaNode(String value, @Nullable Instant expiresAt) {
        MetaNode.Builder builder = luckPerms.getNodeBuilderRegistry()
                .forMeta()
                .key(MANAGED_META_KEY)
                .value(value);
        if (expiresAt != null) {
            builder.expiry(expiresAt);
        }
        return builder.build();
    }
}
