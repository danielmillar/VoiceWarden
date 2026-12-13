package dev.voicewarden.plugin.mute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAccessor;
import java.time.temporal.TemporalAmount;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.context.ContextSet;
import net.luckperms.api.context.ImmutableContextSet;
import net.luckperms.api.model.data.DataMutateResult;
import net.luckperms.api.model.data.NodeMap;
import net.luckperms.api.model.data.TemporaryNodeMergeStrategy;
import net.luckperms.api.model.user.User;
import net.luckperms.api.model.user.UserManager;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeBuilderRegistry;
import net.luckperms.api.node.NodeEqualityPredicate;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.metadata.NodeMetadataKey;
import net.luckperms.api.node.types.MetaNode;
import net.luckperms.api.node.types.PermissionNode;
import net.luckperms.api.util.Tristate;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.Test;

class LuckPermsBridgeTest {

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    private final UUID playerId = UUID.randomUUID();
    private final FakeNodeMap data = new FakeNodeMap();
    private final LuckPermsBridge bridge = new LuckPermsBridge(fakeLuckPerms(playerId, data), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void plasmoVoiceTargetsNegatePlasmoActivationPermissionsAndCleanUpOnRemove() {
        Instant expiry = NOW.plus(Duration.ofMinutes(15));
        MuteMirror.Outcome outcome = bridge.applyAsync(playerId, "survival", expiry, Set.of(MuteMirror.Target.PLASMOVOICE)).join();

        assertEquals(MuteMirror.Outcome.ENFORCED, outcome);
        assertTrue(hasPerm(LuckPermsBridge.PLASMO_PROXIMITY_PERMISSION, false, expiry));
        assertTrue(hasPerm(LuckPermsBridge.PLASMO_WILDCARD_PERMISSION, false, expiry));
        assertTrue(hasPerm(LuckPermsBridge.MUTED_PERMISSION, true, expiry));
        assertFalse(hasPerm(LuckPermsBridge.SPEAK_PERMISSION, false, expiry));
        assertEquals(1, metaMarkerCount());

        bridge.removeAsync(playerId).join();
        assertTrue(data.nodes.isEmpty(), data.nodes.toString());
    }

    @Test
    void switchingTargetsReplacesOwnedNodesForSameServerWithoutRemovingOtherServersNodes() {
        Instant expiry = NOW.plus(Duration.ofMinutes(10));
        assertEquals(MuteMirror.Outcome.ENFORCED,
                bridge.applyAsync(playerId, "lobby", expiry, Set.of(MuteMirror.Target.SVC)).join());
        assertEquals(MuteMirror.Outcome.ENFORCED,
                bridge.applyAsync(playerId, "survival", expiry, Set.of(MuteMirror.Target.PLASMOVOICE)).join());

        assertTrue(hasPerm(LuckPermsBridge.SPEAK_PERMISSION, false, expiry));
        assertTrue(hasPerm(LuckPermsBridge.PLASMO_PROXIMITY_PERMISSION, false, expiry));
        assertTrue(hasPerm(LuckPermsBridge.PLASMO_WILDCARD_PERMISSION, false, expiry));
        assertTrue(hasPerm(LuckPermsBridge.MUTED_PERMISSION, true, expiry));

        bridge.removeOwnedByServerAsync(playerId, "lobby").join();
        assertFalse(hasPerm(LuckPermsBridge.SPEAK_PERMISSION, false, expiry));
        assertTrue(hasPerm(LuckPermsBridge.PLASMO_PROXIMITY_PERMISSION, false, expiry));
        assertTrue(hasPerm(LuckPermsBridge.MUTED_PERMISSION, true, expiry));

        bridge.removeAsync(playerId).join();
        assertTrue(data.nodes.isEmpty(), data.nodes.toString());
    }

    @Test
    void preservesPermanentAdminGrantShorterTempDenyAndContextualGrantAndSignalsNativeFallback() {
        Node adminPermGrant = perm(LuckPermsBridge.SPEAK_PERMISSION, true, null, false);
        Node adminShortTempDeny = perm(LuckPermsBridge.PLASMO_PROXIMITY_PERMISSION, false, NOW.plus(Duration.ofMinutes(5)), false);
        Node contextualGrant = perm(LuckPermsBridge.PLASMO_WILDCARD_PERMISSION, true, null, true);
        data.add(adminPermGrant);
        data.add(adminShortTempDeny);
        data.add(contextualGrant);

        Instant oneHour = NOW.plus(Duration.ofHours(1));
        MuteMirror.Outcome permOutcome = bridge.applyAsync(playerId, "lobby", null, Set.of(MuteMirror.Target.SVC)).join();
        assertEquals(MuteMirror.Outcome.FALLBACK_NATIVE, permOutcome);
        assertTrue(data.nodes.contains(adminPermGrant));

        MuteMirror.Outcome tempOutcome = bridge.applyAsync(playerId, "lobby", oneHour,
                Set.of(MuteMirror.Target.SVC, MuteMirror.Target.PLASMOVOICE)).join();
        assertEquals(MuteMirror.Outcome.FALLBACK_NATIVE, tempOutcome);
        assertTrue(data.nodes.contains(adminPermGrant));
        assertTrue(data.nodes.contains(adminShortTempDeny));
        assertTrue(data.nodes.contains(contextualGrant));

        bridge.removeAsync(playerId).join();
        assertEquals(List.of(adminPermGrant, adminShortTempDeny, contextualGrant), data.nodes);
    }

    @Test
    void permanentMuteDoesNotClaimOrDeletePreExistingAdminPermanentDeny() {
        Node adminPermDeny = perm(LuckPermsBridge.SPEAK_PERMISSION, false, null, false);
        data.add(adminPermDeny);

        assertEquals(MuteMirror.Outcome.ENFORCED,
                bridge.applyAsync(playerId, "lobby", null, Set.of(MuteMirror.Target.SVC)).join());
        assertTrue(data.nodes.contains(adminPermDeny));
        assertTrue(hasPerm(LuckPermsBridge.MUTED_PERMISSION, true, null));

        bridge.removeAsync(playerId).join();
        assertEquals(List.of(adminPermDeny), data.nodes);
    }

    @Test
    void removeWithoutVoiceWardenOwnershipLeavesAdminNodesUntouched() {
        Node adminDeny = perm(LuckPermsBridge.SPEAK_PERMISSION, false, null, false);
        Node adminGrant = perm(LuckPermsBridge.PLASMO_PROXIMITY_PERMISSION, true, null, false);
        Node standaloneMuted = perm(LuckPermsBridge.MUTED_PERMISSION, true, null, false);
        data.add(adminDeny);
        data.add(adminGrant);

        bridge.removeAsync(playerId).join();
        assertEquals(List.of(adminDeny, adminGrant), data.nodes);

        data.nodes.clear();
        data.add(standaloneMuted);
        bridge.removeAsync(playerId).join();
        assertEquals(List.of(standaloneMuted), data.nodes);
    }

    @Test
    void legacyUnmarkedSvcPairIsCleanedWithoutTouchingPlasmoVoiceOrAdminNodes() {
        Node legacyMuted = perm(LuckPermsBridge.MUTED_PERMISSION, true, null, false);
        Node legacySpeakDeny = perm(LuckPermsBridge.SPEAK_PERMISSION, false, null, false);
        Node adminPlasmoDeny = perm(LuckPermsBridge.PLASMO_PROXIMITY_PERMISSION, false, null, false);
        Node adminPlasmoWildcard = perm(LuckPermsBridge.PLASMO_WILDCARD_PERMISSION, false, null, false);
        Node adminWorldDeny = perm(LuckPermsBridge.SPEAK_PERMISSION, false, null, true);
        data.add(legacyMuted);
        data.add(legacySpeakDeny);
        data.add(adminPlasmoDeny);
        data.add(adminPlasmoWildcard);
        data.add(adminWorldDeny);

        bridge.removeAsync(playerId).join();

        assertEquals(List.of(adminPlasmoDeny, adminPlasmoWildcard, adminWorldDeny), data.nodes);
    }

    @Test
    void alreadyExpiredMuteCleansOldOwnedNodesWithoutAddingExpiredNodes() {
        Instant activeExpiry = NOW.plus(Duration.ofMinutes(5));
        bridge.applyAsync(playerId, "lobby", activeExpiry, Set.of(MuteMirror.Target.SVC)).join();
        assertFalse(data.nodes.isEmpty());

        bridge.applyAsync(playerId, "lobby", NOW.minusSeconds(1), Set.of(MuteMirror.Target.SVC)).join();
        assertTrue(data.nodes.isEmpty());
    }

    private boolean hasPerm(String permission, boolean value, @Nullable Instant expiry) {
        return data.nodes.stream().anyMatch(node -> node instanceof PermissionNode perm
                && perm.getPermission().equals(permission)
                && perm.getValue() == value
                && perm.getContexts().isEmpty()
                && Objects.equals(expiry, perm.getExpiry()));
    }

    private long metaMarkerCount() {
        return data.nodes.stream()
                .filter(node -> node instanceof MetaNode meta && LuckPermsBridge.MANAGED_META_KEY.equals(meta.getMetaKey()))
                .count();
    }

    private static FakePermissionNode perm(String permission, boolean value, @Nullable Instant expiry, boolean contextual) {
        return new FakePermissionNode(permission, value, expiry, contextual ? nonEmptyContexts() : emptyContexts());
    }

    private static ImmutableContextSet emptyContexts() {
        ImmutableContextSet set = mock(ImmutableContextSet.class);
        when(set.isEmpty()).thenReturn(true);
        return set;
    }

    private static ImmutableContextSet nonEmptyContexts() {
        ImmutableContextSet set = mock(ImmutableContextSet.class);
        when(set.isEmpty()).thenReturn(false);
        return set;
    }

    private static LuckPerms fakeLuckPerms(UUID playerId, FakeNodeMap nodeMap) {
        LuckPerms lp = mock(LuckPerms.class);
        UserManager users = mock(UserManager.class);
        User user = mock(User.class);
        NodeBuilderRegistry registry = mock(NodeBuilderRegistry.class);
        when(user.data()).thenReturn(nodeMap);
        when(users.modifyUser(eq(playerId), any())).thenAnswer(inv -> {
            Consumer<User> action = inv.getArgument(1);
            action.accept(user);
            return CompletableFuture.completedFuture(null);
        });
        when(registry.forPermission()).thenAnswer(inv -> new FakePermissionNodeBuilder());
        when(registry.forMeta()).thenAnswer(inv -> new FakeMetaNodeBuilder());
        when(lp.getUserManager()).thenReturn(users);
        when(lp.getNodeBuilderRegistry()).thenReturn(registry);
        return lp;
    }

    private static final class FakeNodeMap implements NodeMap {
        final List<Node> nodes = new ArrayList<>();

        @Override
        public @NonNull Map<ImmutableContextSet, Collection<Node>> toMap() {
            throw new UnsupportedOperationException();
        }

        @Override
        public @NonNull Collection<Node> toCollection() {
            return List.copyOf(nodes);
        }

        @Override
        public @NonNull Tristate contains(@NonNull Node node, @NonNull NodeEqualityPredicate equalityPredicate) {
            for (Node existing : nodes) {
                if (existing.equals(node)) {
                    return Tristate.of(existing.getValue());
                }
            }
            return Tristate.UNDEFINED;
        }

        @Override
        public @NonNull DataMutateResult add(@NonNull Node node) {
            for (int i = 0; i < nodes.size(); i++) {
                Node existing = nodes.get(i);
                if (!sameSlotIgnoringValueAndExpiryTime(existing, node)) {
                    continue;
                }
                if (existing.getValue() == node.getValue()) {
                    return DataMutateResult.FAIL_ALREADY_HAS;
                }
                nodes.remove(i);
                nodes.add(node);
                return DataMutateResult.SUCCESS;
            }
            nodes.add(node);
            return DataMutateResult.SUCCESS;
        }

        private static boolean sameSlotIgnoringValueAndExpiryTime(Node a, Node b) {
            return a.getKey().equals(b.getKey())
                    && a.getContexts().isEmpty() == b.getContexts().isEmpty()
                    && a.hasExpiry() == b.hasExpiry();
        }

        @Override
        public DataMutateResult.@NonNull WithMergedNode add(@NonNull Node node, @NonNull TemporaryNodeMergeStrategy strategy) {
            throw new UnsupportedOperationException();
        }

        @Override
        public @NonNull DataMutateResult remove(@NonNull Node node) {
            return nodes.remove(node) ? DataMutateResult.SUCCESS : DataMutateResult.FAIL_LACKS;
        }

        @Override
        public void clear() {
            nodes.clear();
        }

        @Override
        public void clear(@NonNull Predicate<? super Node> test) {
            nodes.removeIf(test);
        }

        @Override
        public void clear(@NonNull ContextSet contextSet) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clear(@NonNull ContextSet contextSet, @NonNull Predicate<? super Node> test) {
            throw new UnsupportedOperationException();
        }
    }

    private abstract static class FakeNodeBase<N extends net.luckperms.api.node.ScopedNode<N, B>, B extends net.luckperms.api.node.NodeBuilder<N, B>>
            implements net.luckperms.api.node.ScopedNode<N, B> {
        final String key;
        final boolean value;
        final @Nullable Instant expiry;
        final ImmutableContextSet contexts;

        FakeNodeBase(String key, boolean value, @Nullable Instant expiry, ImmutableContextSet contexts) {
            this.key = key;
            this.value = value;
            this.expiry = expiry == null ? null : Instant.ofEpochSecond(expiry.getEpochSecond());
            this.contexts = contexts;
        }

        @Override
        public @NonNull String getKey() {
            return key;
        }

        @Override
        public boolean getValue() {
            return value;
        }

        @Override
        public @NonNull Collection<String> resolveShorthand() {
            return List.of();
        }

        @Override
        public boolean hasExpiry() {
            return expiry != null;
        }

        @Override
        public @Nullable Instant getExpiry() {
            return expiry;
        }

        @Override
        public boolean hasExpired() {
            return false;
        }

        @Override
        public @Nullable Duration getExpiryDuration() {
            return null;
        }

        @Override
        public @NonNull ImmutableContextSet getContexts() {
            return contexts;
        }

        @Override
        public <T> Optional<T> getMetadata(@NonNull NodeMetadataKey<T> key) {
            return Optional.empty();
        }

        @Override
        public boolean equals(@NonNull Node other, @NonNull NodeEqualityPredicate equalityPredicate) {
            return equals(other);
        }

        @Override
        public @NonNull B toBuilder() {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakePermissionNode extends FakeNodeBase<PermissionNode, PermissionNode.Builder> implements PermissionNode {
        FakePermissionNode(String permission, boolean value, @Nullable Instant expiry, ImmutableContextSet contexts) {
            super(permission, value, expiry, contexts);
        }

        @Override
        public @NonNull String getPermission() {
            return key;
        }

        @Override
        public boolean isWildcard() {
            return key.endsWith(".*");
        }

        @Override
        public OptionalInt getWildcardLevel() {
            return OptionalInt.empty();
        }

        @Override
        public @NonNull NodeType<PermissionNode> getType() {
            return NodeType.PERMISSION;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof FakePermissionNode other
                    && key.equals(other.key)
                    && value == other.value
                    && Objects.equals(expiry, other.expiry)
                    && contexts.isEmpty() == other.contexts.isEmpty();
        }

        @Override
        public int hashCode() {
            return Objects.hash(key, value, expiry, contexts.isEmpty());
        }

        @Override
        public String toString() {
            return key + "=" + value + (expiry == null ? "" : "@" + expiry) + (contexts.isEmpty() ? "" : "[ctx]");
        }
    }

    private static final class FakeMetaNode extends FakeNodeBase<MetaNode, MetaNode.Builder> implements MetaNode {
        final String metaKey;
        final String metaValue;

        FakeMetaNode(String metaKey, String metaValue, @Nullable Instant expiry, ImmutableContextSet contexts) {
            super("meta." + metaKey + "." + metaValue, true, expiry, contexts);
            this.metaKey = metaKey;
            this.metaValue = metaValue;
        }

        @Override
        public @NonNull String getMetaKey() {
            return metaKey;
        }

        @Override
        public @NonNull String getMetaValue() {
            return metaValue;
        }

        @Override
        public @NonNull NodeType<MetaNode> getType() {
            return NodeType.META;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof FakeMetaNode other
                    && metaKey.equals(other.metaKey)
                    && metaValue.equals(other.metaValue)
                    && Objects.equals(expiry, other.expiry)
                    && contexts.isEmpty() == other.contexts.isEmpty();
        }

        @Override
        public int hashCode() {
            return Objects.hash(metaKey, metaValue, expiry, contexts.isEmpty());
        }

        @Override
        public String toString() {
            return "meta:" + metaKey + "=" + metaValue + (expiry == null ? "" : "@" + expiry);
        }
    }

    private static final class FakePermissionNodeBuilder implements PermissionNode.Builder {
        private String permission = "";
        private boolean value = true;
        private @Nullable Instant expiry;

        @Override
        public PermissionNode.@NonNull Builder permission(@NonNull String permission) {
            this.permission = permission;
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder value(boolean value) {
            this.value = value;
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder negated(boolean negated) {
            this.value = !negated;
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder expiry(long expiryEpochSeconds) {
            this.expiry = Instant.ofEpochSecond(expiryEpochSeconds);
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder expiry(@Nullable TemporalAccessor expiry) {
            this.expiry = expiry == null ? null : Instant.from(expiry);
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder expiry(@Nullable TemporalAmount duration) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PermissionNode.@NonNull Builder clearExpiry() {
            this.expiry = null;
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder context(@NonNull ContextSet contextSet) {
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder withContext(@NonNull String key, @NonNull String value) {
            return this;
        }

        @Override
        public PermissionNode.@NonNull Builder withContext(@NonNull ContextSet contextSet) {
            return this;
        }

        @Override
        public <T> PermissionNode.@NonNull Builder withMetadata(@NonNull NodeMetadataKey<T> key, @Nullable T metadata) {
            return this;
        }

        @Override
        public @NonNull PermissionNode build() {
            return new FakePermissionNode(permission, value, expiry, emptyContexts());
        }
    }

    private static final class FakeMetaNodeBuilder implements MetaNode.Builder {
        private String key = "";
        private String metaValue = "";
        private @Nullable Instant expiry;

        @Override
        public MetaNode.@NonNull Builder key(@NonNull String key) {
            this.key = key;
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder value(@NonNull String value) {
            this.metaValue = value;
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder value(boolean value) {
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder negated(boolean negated) {
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder expiry(long expiryEpochSeconds) {
            this.expiry = Instant.ofEpochSecond(expiryEpochSeconds);
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder expiry(@Nullable TemporalAccessor expiry) {
            this.expiry = expiry == null ? null : Instant.from(expiry);
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder expiry(@Nullable TemporalAmount duration) {
            throw new UnsupportedOperationException();
        }

        @Override
        public MetaNode.@NonNull Builder clearExpiry() {
            this.expiry = null;
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder context(@NonNull ContextSet contextSet) {
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder withContext(@NonNull String key, @NonNull String value) {
            return this;
        }

        @Override
        public MetaNode.@NonNull Builder withContext(@NonNull ContextSet contextSet) {
            return this;
        }

        @Override
        public <T> MetaNode.@NonNull Builder withMetadata(@NonNull NodeMetadataKey<T> key, @Nullable T metadata) {
            return this;
        }

        @Override
        public @NonNull MetaNode build() {
            return new FakeMetaNode(key, metaValue, expiry, emptyContexts());
        }
    }
}
