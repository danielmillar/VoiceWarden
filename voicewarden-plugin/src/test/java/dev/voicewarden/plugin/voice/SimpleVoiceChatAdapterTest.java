package dev.voicewarden.plugin.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.events.EntitySoundPacketEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.LeaveGroupEvent;
import de.maxhenkel.voicechat.api.events.LocationalSoundPacketEvent;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.SoundPacketEvent;
import de.maxhenkel.voicechat.api.events.StaticSoundPacketEvent;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.MicrophonePacket;
import de.maxhenkel.voicechat.api.packets.SoundPacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import dev.voicewarden.core.config.MutesConfig;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Server;
import org.bukkit.plugin.ServicesManager;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SimpleVoiceChatAdapterTest {

    private static final byte[] OPUS = {1, 2, 3, 4};

    private final UUID speaker = UUID.randomUUID();
    private final FakeGate gate = new FakeGate();
    private final RecordingSink sink = new RecordingSink();
    private final BukkitVoicechatService voicechat = mock(BukkitVoicechatService.class);
    private final Server server = serverWith(voicechat);

    private static Server serverWith(BukkitVoicechatService service) {
        Server server = mock(Server.class);
        ServicesManager services = mock(ServicesManager.class);
        lenient().when(services.load(BukkitVoicechatService.class)).thenReturn(service);
        lenient().when(server.getServicesManager()).thenReturn(services);
        return server;
    }

    static MutesConfig.Block block(boolean proximity, boolean whisper, MutesConfig.GroupBlock groups, List<String> allowed, boolean listen) {
        return new MutesConfig.Block(proximity, whisper, groups, allowed, listen);
    }

    private SimpleVoiceChatAdapter adapter(MutesConfig.Block block, boolean monitorGroups) {
        VoicePacketPolicy policy = new VoicePacketPolicy(gate, new VoicePacketPolicy.Settings(block, monitorGroups));
        SimpleVoiceChatAdapter adapter = new SimpleVoiceChatAdapter(server, policy, sink);
        adapter.register();
        return adapter;
    }

    private SimpleVoiceChatAdapter defaultAdapter() {
        return adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), true);
    }

    private MicrophonePacketEvent microphone(UUID id, @Nullable String groupName, @Nullable Group.Type type, boolean whisper, byte[] opus) {
        MicrophonePacketEvent event = mock(MicrophonePacketEvent.class);
        VoicechatConnection connection = mock(VoicechatConnection.class);
        ServerPlayer player = mock(ServerPlayer.class);
        MicrophonePacket packet = mock(MicrophonePacket.class);
        lenient().when(player.getUuid()).thenReturn(id);
        lenient().when(connection.getPlayer()).thenReturn(player);
        lenient().when(connection.isInGroup()).thenReturn(groupName != null);
        if (groupName != null) {
            Group group = mock(Group.class);
            lenient().when(group.getId()).thenReturn(UUID.nameUUIDFromBytes(groupName.getBytes(StandardCharsets.UTF_8)));
            lenient().when(group.getName()).thenReturn(groupName);
            lenient().when(group.getType()).thenReturn(type);
            lenient().when(connection.getGroup()).thenReturn(group);
        }
        lenient().when(packet.isWhispering()).thenReturn(whisper);
        lenient().when(packet.getOpusEncodedData()).thenReturn(opus);
        lenient().when(event.getSenderConnection()).thenReturn(connection);
        lenient().when(event.getPacket()).thenReturn(packet);
        return event;
    }

    @Test
    void unmutedConsentingSpeakerIsCopiedIntoThePipeline() {
        MicrophonePacketEvent event = microphone(speaker, null, null, false, OPUS);
        defaultAdapter().onMicrophone(event);
        verify(event, never()).cancel();
        assertEquals(List.of("opus " + speaker + " 4"), sink.calls);
    }

    @Test
    void monitoredSpeakerReportsTheirVoiceGroupForConversationContext() {
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        adapter.onMicrophone(microphone(speaker, null, null, false, OPUS));
        adapter.onMicrophone(microphone(speaker, "Party", Group.Type.NORMAL, false, OPUS));

        UUID party = UUID.nameUUIDFromBytes("Party".getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of(speaker + " null", speaker + " " + party), sink.groups);
    }

    @Test
    void unmonitoredSpeakersAreNotTrackedForConversationContext() {
        gate.muted.add(speaker);
        SimpleVoiceChatAdapter adapter = adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), false);
        adapter.onMicrophone(microphone(speaker, null, null, false, OPUS));
        adapter.onMicrophone(microphone(UUID.randomUUID(), "Party", Group.Type.NORMAL, false, OPUS));

        assertTrue(sink.groups.isEmpty(), sink.groups.toString());
    }

    @Test
    void emptyOpusPayloadMarksSpeakingStopped() {
        defaultAdapter().onMicrophone(microphone(speaker, null, null, false, new byte[0]));
        assertEquals(List.of("stopped " + speaker), sink.calls);
    }

    @Test
    void mutedProximitySpeakerIsCancelledAndNotified() {
        gate.muted.add(speaker);
        MicrophonePacketEvent event = microphone(speaker, null, null, false, OPUS);
        defaultAdapter().onMicrophone(event);
        verify(event).cancel();
        assertEquals(List.of(speaker), gate.attempts);
        assertTrue(sink.calls.isEmpty());
    }

    @ParameterizedTest(name = "proximity={0} whisper={1} whispering={2} -> blocked={3}")
    @CsvSource({
        "true, true, false, true",
        "true, true, true, true",
        "false, true, false, false",
        "false, true, true, true",
        "true, false, true, false",
        "true, false, false, true",
    })
    void proximityAndWhisperBlocking(boolean proximity, boolean whisper, boolean whispering, boolean blocked) {
        gate.muted.add(speaker);
        MicrophonePacketEvent event = microphone(speaker, null, null, whispering, OPUS);
        adapter(block(proximity, whisper, MutesConfig.GroupBlock.ALL, List.of(), false), true).onMicrophone(event);
        verify(event, blocked ? org.mockito.Mockito.times(1) : never()).cancel();
        assertEquals(!blocked, !sink.calls.isEmpty());
    }

    @ParameterizedTest(name = "groups={0} type={1} -> blocked={2}")
    @CsvSource({
        "ALL, NORMAL, true",
        "ALL, OPEN, true",
        "NONE, OPEN, false",
        "NONE, ISOLATED, false",
        "OPEN_ONLY, OPEN, true",
        "OPEN_ONLY, NORMAL, false",
        "OPEN_ONLY, ISOLATED, false",
    })
    void groupBlocking(MutesConfig.GroupBlock groups, String type, boolean blocked) {
        gate.muted.add(speaker);
        Group.Type groupType = switch (type) {
            case "OPEN" -> Group.Type.OPEN;
            case "ISOLATED" -> Group.Type.ISOLATED;
            default -> Group.Type.NORMAL;
        };
        MicrophonePacketEvent event = microphone(speaker, "Party", groupType, false, OPUS);
        adapter(block(true, true, groups, List.of(), false), true).onMicrophone(event);
        verify(event, blocked ? org.mockito.Mockito.times(1) : never()).cancel();
    }

    @Test
    void allowedGroupsOverrideGroupBlockingCaseInsensitively() {
        gate.muted.add(speaker);
        gate.allowedGroups.add("staff help");
        MicrophonePacketEvent allowed = microphone(speaker, "Staff Help", Group.Type.NORMAL, false, OPUS);
        MicrophonePacketEvent other = microphone(speaker, "Party", Group.Type.NORMAL, false, OPUS);
        SimpleVoiceChatAdapter adapter = adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of("Staff Help"), false), true);
        adapter.onMicrophone(allowed);
        adapter.onMicrophone(other);
        verify(allowed, never()).cancel();
        verify(other).cancel();
    }

    @Test
    void groupVoiceIsNotMonitoredWhenMonitorGroupsIsOff() {
        SimpleVoiceChatAdapter adapter = adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), false);
        adapter.onMicrophone(microphone(speaker, "Party", Group.Type.NORMAL, false, OPUS));
        adapter.onMicrophone(microphone(speaker, "Secret", Group.Type.ISOLATED, false, OPUS));
        assertTrue(sink.calls.isEmpty());
        adapter.onMicrophone(microphone(speaker, null, null, false, OPUS));
        assertEquals(1, sink.calls.size());
    }

    @Test
    void openGroupVoiceIsStillMonitoredWhenMonitorGroupsIsOff() {
        SimpleVoiceChatAdapter adapter = adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), false);
        adapter.onMicrophone(microphone(speaker, "Town Square", Group.Type.OPEN, false, OPUS));
        assertEquals(List.of("opus " + speaker + " 4"), sink.calls);
    }

    @Test
    void openGroupAllowsGroupMembersButBlocksProximityDeliveryForMutedSpeaker() {
        gate.muted.add(speaker);
        gate.allowedGroups.add("staff help");
        UUID bystander = UUID.randomUUID();
        UUID teammate = UUID.randomUUID();
        SimpleVoiceChatAdapter adapter = adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of("Staff Help"), false), true);

        MicrophonePacketEvent mic = microphone(speaker, "Staff Help", Group.Type.OPEN, false, OPUS);
        adapter.onMicrophone(mic);
        verify(mic, never()).cancel();

        StaticSoundPacketEvent toGroup = soundBetween(StaticSoundPacketEvent.class, speaker, teammate, SoundPacketEvent.SOURCE_GROUP);
        adapter.onSound(toGroup);
        verify(toGroup, never()).cancel();

        EntitySoundPacketEvent toBystander = entitySoundBetween(speaker, bystander, SoundPacketEvent.SOURCE_PROXIMITY, false);
        adapter.onSound(toBystander);
        verify(toBystander).cancel();

        LocationalSoundPacketEvent spectatorLocational = soundBetween(
                LocationalSoundPacketEvent.class, speaker, bystander, SoundPacketEvent.SOURCE_SPECTATOR);
        adapter.onSound(spectatorLocational);
        verify(spectatorLocational).cancel();

        StaticSoundPacketEvent spectatorPossession = soundBetween(
                StaticSoundPacketEvent.class, speaker, bystander, SoundPacketEvent.SOURCE_SPECTATOR);
        adapter.onSound(spectatorPossession);
        verify(spectatorPossession).cancel();

        EntitySoundPacketEvent pluginAudio = entitySoundBetween(speaker, bystander, SoundPacketEvent.SOURCE_PLUGIN, false);
        adapter.onSound(pluginAudio);
        verify(pluginAudio, never()).cancel();
    }

    @Test
    void openGroupProximityBlockingRespectsSeparateProximityAndWhisperFlags() {
        gate.muted.add(speaker);
        UUID bystander = UUID.randomUUID();
        SimpleVoiceChatAdapter whisperOnlyBlocked = adapter(block(false, true, MutesConfig.GroupBlock.NONE, List.of(), false), true);

        EntitySoundPacketEvent normalProximity = entitySoundBetween(speaker, bystander, SoundPacketEvent.SOURCE_PROXIMITY, false);
        EntitySoundPacketEvent whisperProximity = entitySoundBetween(speaker, bystander, SoundPacketEvent.SOURCE_PROXIMITY, true);
        whisperOnlyBlocked.onSound(normalProximity);
        whisperOnlyBlocked.onSound(whisperProximity);
        verify(normalProximity, never()).cancel();
        verify(whisperProximity).cancel();

        SimpleVoiceChatAdapter proximityOnlyBlocked = adapter(block(true, false, MutesConfig.GroupBlock.NONE, List.of(), false), true);
        EntitySoundPacketEvent normal2 = entitySoundBetween(speaker, bystander, SoundPacketEvent.SOURCE_PROXIMITY, false);
        EntitySoundPacketEvent whisper2 = entitySoundBetween(speaker, bystander, SoundPacketEvent.SOURCE_PROXIMITY, true);
        proximityOnlyBlocked.onSound(normal2);
        proximityOnlyBlocked.onSound(whisper2);
        verify(normal2).cancel();
        verify(whisper2, never()).cancel();
    }

    @Test
    void spectatorDeliveriesPreserveWhisperPolicyForLocationalAndPossessionPackets() {
        gate.muted.add(speaker);
        UUID bystander = UUID.randomUUID();
        UUID teammate = UUID.randomUUID();

        SimpleVoiceChatAdapter whisperAllowedOnly = adapter(block(true, false, MutesConfig.GroupBlock.NONE, List.of(), false), true);
        MicrophonePacketEvent whisperMic = microphoneWithSequence(speaker, null, null, true, OPUS, 41L);
        whisperAllowedOnly.onMicrophone(whisperMic);
        verify(whisperMic, never()).cancel();

        LocationalSoundPacketEvent allowedSpectatorLocational = spectatorSound(LocationalSoundPacketEvent.class, LocationalSoundPacket.class, speaker, bystander, 41L);
        StaticSoundPacketEvent allowedSpectatorPossession = spectatorSound(StaticSoundPacketEvent.class, StaticSoundPacket.class, speaker, bystander, 41L);
        whisperAllowedOnly.onSound(allowedSpectatorLocational);
        whisperAllowedOnly.onSound(allowedSpectatorPossession);
        verify(allowedSpectatorLocational, never()).cancel();
        verify(allowedSpectatorPossession, never()).cancel();

        SimpleVoiceChatAdapter whisperBlockedOnly = adapter(block(false, true, MutesConfig.GroupBlock.NONE, List.of(), false), true);
        MicrophonePacketEvent openGroupWhisper = microphoneWithSequence(speaker, "Lobby", Group.Type.OPEN, true, OPUS, 42L);
        whisperBlockedOnly.onMicrophone(openGroupWhisper);
        verify(openGroupWhisper, never()).cancel();

        StaticSoundPacketEvent toGroup = soundBetween(StaticSoundPacketEvent.class, speaker, teammate, SoundPacketEvent.SOURCE_GROUP);
        LocationalSoundPacketEvent blockedSpectatorLocational = spectatorSound(LocationalSoundPacketEvent.class, LocationalSoundPacket.class, speaker, bystander, 42L);
        StaticSoundPacketEvent blockedSpectatorPossession = spectatorSound(StaticSoundPacketEvent.class, StaticSoundPacket.class, speaker, bystander, 42L);
        whisperBlockedOnly.onSound(toGroup);
        whisperBlockedOnly.onSound(blockedSpectatorLocational);
        whisperBlockedOnly.onSound(blockedSpectatorPossession);
        verify(toGroup, never()).cancel();
        verify(blockedSpectatorLocational).cancel();
        verify(blockedSpectatorPossession).cancel();

        PlayerDisconnectedEvent disconnect = mock(PlayerDisconnectedEvent.class);
        when(disconnect.getPlayerUuid()).thenReturn(speaker);
        whisperBlockedOnly.onDisconnect(disconnect);

        LocationalSoundPacketEvent afterDisconnect = spectatorSound(LocationalSoundPacketEvent.class, LocationalSoundPacket.class, speaker, bystander, 42L);
        whisperBlockedOnly.onSound(afterDisconnect);
        verify(afterDisconnect, never()).cancel();
    }

    @Test
    void registeringAfterServerLoadMarksRestartRequiredWithoutPretendingToHook() {
        VoicePacketPolicy policy = new VoicePacketPolicy(gate,
                new VoicePacketPolicy.Settings(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), true));
        SimpleVoiceChatAdapter adapter = new SimpleVoiceChatAdapter(server, policy, sink);
        adapter.onServerLoad();
        adapter.register();

        verify(voicechat, never()).registerPlugin(adapter);
        assertFalse(adapter.isActive());
        assertFalse(adapter.isHooked());
        assertTrue(adapter.requiresRestartToHook());
        assertFalse(adapter.canActivateWithoutRestart());
    }

    @Test
    void startupRegisteredAdapterCanReactivateAfterServerLoadWhenEventsWereRegistered() {
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        adapter.registerEvents(mock(EventRegistration.class));
        adapter.onServerLoad();

        assertTrue(adapter.isHooked());
        assertFalse(adapter.requiresRestartToHook());
        assertTrue(adapter.canActivateWithoutRestart());

        adapter.unregister();
        adapter.register();
        assertTrue(adapter.isActive());
        assertTrue(adapter.isHooked());
        assertFalse(adapter.requiresRestartToHook());
    }

    @Test
    void startupRegisteredAdapterReportsUnhookedIfVerifyRunsWithoutEventRegistrationAndRecoversWhenEventsArriveLate() {
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        java.util.concurrent.atomic.AtomicInteger readyCallbacks = new java.util.concurrent.atomic.AtomicInteger();
        adapter.onHookReady(readyCallbacks::incrementAndGet);

        adapter.onServerLoad();
        assertTrue(adapter.isActive());
        assertTrue(adapter.isHooked());
        assertFalse(adapter.requiresRestartToHook());

        adapter.verifyStartupHook();
        assertFalse(adapter.isActive());
        assertFalse(adapter.isHooked());
        assertTrue(adapter.requiresRestartToHook());
        assertFalse(adapter.canActivateWithoutRestart());

        adapter.registerEvents(mock(EventRegistration.class));
        assertTrue(adapter.isActive());
        assertTrue(adapter.isHooked());
        assertFalse(adapter.requiresRestartToHook());
        assertTrue(adapter.canActivateWithoutRestart());
        assertEquals(1, readyCallbacks.get());

        adapter.onMicrophone(microphone(speaker, null, null, false, OPUS));
        assertEquals(List.of("opus " + speaker + " 4"), sink.calls);
    }

    @Test
    void startupRegisteredAdapterStaysActiveWhenEventsArriveAfterServerLoadOnFirstTick() {
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        adapter.onServerLoad();
        adapter.registerEvents(mock(EventRegistration.class));
        adapter.verifyStartupHook();

        assertTrue(adapter.isActive());
        assertTrue(adapter.isHooked());
        assertFalse(adapter.requiresRestartToHook());

        adapter.onMicrophone(microphone(speaker, null, null, false, OPUS));
        assertEquals(List.of("opus " + speaker + " 4"), sink.calls);
    }

    @Test
    void unregisteredAdapterDoesNotReactivateWhenLateEventsArrive() {
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        adapter.onServerLoad();
        adapter.unregister();
        adapter.registerEvents(mock(EventRegistration.class));

        assertFalse(adapter.isActive());
        assertFalse(adapter.isHooked());
        assertTrue(adapter.canActivateWithoutRestart());
    }

    @Test
    void mutedPlayerInGroupIsStillBlockedWhenGroupMonitoringIsOff() {
        gate.muted.add(speaker);
        MicrophonePacketEvent event = microphone(speaker, "Party", Group.Type.NORMAL, false, OPUS);
        adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), false).onMicrophone(event);
        verify(event).cancel();
    }

    @Test
    void bypassSkipsMonitoringButNotMutes() {
        UUID bypassed = UUID.randomUUID();
        gate.bypass.add(bypassed);
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        MicrophonePacketEvent open = microphone(bypassed, null, null, false, OPUS);
        adapter.onMicrophone(open);
        verify(open, never()).cancel();
        assertTrue(sink.calls.isEmpty());

        gate.muted.add(bypassed);
        MicrophonePacketEvent event = microphone(bypassed, null, null, false, OPUS);
        adapter.onMicrophone(event);
        verify(event).cancel();
    }

    @Test
    void missingConsentDisablesTalkingAndListeningUntilAccepted() {
        UUID denied = UUID.randomUUID();
        gate.noConsent.add(denied);
        SimpleVoiceChatAdapter adapter = defaultAdapter();

        MicrophonePacketEvent talk = microphone(denied, null, null, false, OPUS);
        adapter.onMicrophone(talk);
        verify(talk).cancel();
        assertEquals(List.of(denied), gate.unconsentedAttempts);
        assertTrue(gate.attempts.isEmpty());
        assertTrue(sink.calls.isEmpty());

        EntitySoundPacketEvent incoming = soundTo(EntitySoundPacketEvent.class, denied);
        adapter.onSound(incoming);
        verify(incoming).cancel();

        gate.noConsent.remove(denied);
        MicrophonePacketEvent acceptedTalk = microphone(denied, null, null, false, OPUS);
        EntitySoundPacketEvent acceptedIncoming = soundTo(EntitySoundPacketEvent.class, denied);
        adapter.onMicrophone(acceptedTalk);
        adapter.onSound(acceptedIncoming);
        verify(acceptedTalk, never()).cancel();
        verify(acceptedIncoming, never()).cancel();
        assertEquals(List.of("opus " + denied + " 4"), sink.calls);
    }

    @Test
    void listenBlockingCancelsSoundToMutedReceiversOnlyWhenEnabled() {
        UUID listener = UUID.randomUUID();
        gate.muted.add(listener);
        EntitySoundPacketEvent entitySound = soundTo(EntitySoundPacketEvent.class, listener);
        StaticSoundPacketEvent staticSound = soundTo(StaticSoundPacketEvent.class, listener);

        defaultAdapter().onSound(entitySound);
        verify(entitySound, never()).cancel();

        SimpleVoiceChatAdapter listening = adapter(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), true), true);
        listening.onSound(entitySound);
        listening.onSound(staticSound);
        verify(entitySound).cancel();
        verify(staticSound).cancel();

        EntitySoundPacketEvent toUnmuted = soundTo(EntitySoundPacketEvent.class, UUID.randomUUID());
        listening.onSound(toUnmuted);
        verify(toUnmuted, never()).cancel();
    }

    @Test
    void registersWithVoicechatOnceAcrossReloads() {
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        adapter.unregister();
        adapter.register();
        verify(voicechat).registerPlugin(adapter);
        assertTrue(adapter.isActive());
    }

    @Test
    void missingVoicechatServiceFailsLoudly() {
        SimpleVoiceChatAdapter adapter = new SimpleVoiceChatAdapter(serverWith(null),
                new VoicePacketPolicy(gate, new VoicePacketPolicy.Settings(block(true, true, MutesConfig.GroupBlock.ALL, List.of(), false), true)), sink);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, adapter::register);
        assertFalse(adapter.isActive());
    }

    @Test
    void missingSenderConnectionIsIgnored() {
        MicrophonePacketEvent event = mock(MicrophonePacketEvent.class);
        when(event.getSenderConnection()).thenReturn(null);
        defaultAdapter().onMicrophone(event);
        verify(event, never()).cancel();
    }

    @Test
    void unregisteredAdapterLetsEverythingThrough() {
        gate.muted.add(speaker);
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        adapter.unregister();
        MicrophonePacketEvent event = microphone(speaker, null, null, false, OPUS);
        adapter.onMicrophone(event);
        verify(event, never()).cancel();
        assertFalse(adapter.isActive());
    }

    @Test
    void disconnectRemovesThePlayerFromThePipeline() {
        PlayerDisconnectedEvent event = mock(PlayerDisconnectedEvent.class);
        when(event.getPlayerUuid()).thenReturn(speaker);
        defaultAdapter().onDisconnect(event);
        assertEquals(List.of("left " + speaker), sink.calls);
    }

    @Test
    void joinAndLeaveGroupEventsUpdateSpeakerGroupWithoutMicrophonePackets() {
        SimpleVoiceChatAdapter adapter = defaultAdapter();
        EventRegistration registration = mock(EventRegistration.class);
        adapter.registerEvents(registration);
        verify(registration).registerEvent(org.mockito.ArgumentMatchers.eq(JoinGroupEvent.class),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
        verify(registration).registerEvent(org.mockito.ArgumentMatchers.eq(LeaveGroupEvent.class),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());

        UUID partyId = UUID.randomUUID();
        Group party = mock(Group.class);
        when(party.getId()).thenReturn(partyId);
        VoicechatConnection conn = connection(speaker);

        JoinGroupEvent joined = mock(JoinGroupEvent.class);
        when(joined.getConnection()).thenReturn(conn);
        when(joined.getGroup()).thenReturn(party);
        adapter.onJoinGroup(joined);

        LeaveGroupEvent left = mock(LeaveGroupEvent.class);
        when(left.getConnection()).thenReturn(conn);
        adapter.onLeaveGroup(left);

        assertEquals(List.of(speaker + " " + partyId, speaker + " null"), sink.groups);

        adapter.unregister();
        adapter.onJoinGroup(joined);
        adapter.onLeaveGroup(left);
        assertEquals(2, sink.groups.size());
    }

    private static <T extends SoundPacketEvent<?>> T soundTo(Class<T> type, UUID receiver) {
        T event = mock(type);
        VoicechatConnection connection = connection(receiver);
        when(event.getReceiverConnection()).thenReturn(connection);
        return event;
    }

    private static <T extends SoundPacketEvent<?>> T soundBetween(Class<T> type, UUID sender, UUID receiver, String source) {
        T event = mock(type);
        VoicechatConnection senderConnection = connection(sender);
        VoicechatConnection receiverConnection = connection(receiver);
        lenient().when(event.getSenderConnection()).thenReturn(senderConnection);
        lenient().when(event.getReceiverConnection()).thenReturn(receiverConnection);
        lenient().when(event.getSource()).thenReturn(source);
        return event;
    }

    private static EntitySoundPacketEvent entitySoundBetween(UUID sender, UUID receiver, String source, boolean whispering) {
        EntitySoundPacketEvent event = soundBetween(EntitySoundPacketEvent.class, sender, receiver, source);
        EntitySoundPacket packet = mock(EntitySoundPacket.class);
        lenient().when(packet.isWhispering()).thenReturn(whispering);
        lenient().when(event.getPacket()).thenReturn(packet);
        return event;
    }

    private MicrophonePacketEvent microphoneWithSequence(
            UUID id,
            @Nullable String groupName,
            @Nullable Group.Type type,
            boolean whisper,
            byte[] opus,
            long sequenceNumber) {
        MicrophonePacketEvent event = microphone(id, groupName, type, whisper, opus);
        MicrophonePacket packet = event.getPacket();
        StaticSoundPacket built = mock(StaticSoundPacket.class);
        lenient().when(built.getSequenceNumber()).thenReturn(sequenceNumber);
        StaticSoundPacket.Builder<?> builder = mock(StaticSoundPacket.Builder.class);
        lenient().when(builder.build()).thenReturn(built);
        lenient().doReturn(builder).when(packet).staticSoundPacketBuilder();
        return event;
    }

    private static <P extends SoundPacket, E extends SoundPacketEvent<P>> E spectatorSound(
            Class<E> eventType,
            Class<P> packetType,
            UUID sender,
            UUID receiver,
            long sequenceNumber) {
        E event = soundBetween(eventType, sender, receiver, SoundPacketEvent.SOURCE_SPECTATOR);
        P packet = mock(packetType);
        lenient().when(packet.getSequenceNumber()).thenReturn(sequenceNumber);
        lenient().when(event.getPacket()).thenReturn(packet);
        return event;
    }

    private static VoicechatConnection connection(UUID playerId) {
        VoicechatConnection connection = mock(VoicechatConnection.class);
        ServerPlayer player = mock(ServerPlayer.class);
        lenient().when(player.getUuid()).thenReturn(playerId);
        lenient().when(connection.getPlayer()).thenReturn(player);
        return connection;
    }

    static final class FakeGate implements VoicePacketGate {
        final Set<UUID> muted = new HashSet<>();
        final Set<UUID> bypass = new HashSet<>();
        final Set<UUID> noConsent = new HashSet<>();
        final Set<String> allowedGroups = new HashSet<>();
        final List<UUID> attempts = new ArrayList<>();
        final List<UUID> unconsentedAttempts = new ArrayList<>();

        @Override
        public boolean isMuted(UUID playerId) {
            return muted.contains(playerId);
        }

        @Override
        public boolean hasBypass(UUID playerId) {
            return bypass.contains(playerId);
        }

        @Override
        public boolean hasConsentForMonitoring(UUID playerId) {
            return !noConsent.contains(playerId);
        }

        @Override
        public boolean isGroupAllowedWhileMuted(String groupName) {
            return allowedGroups.contains(groupName.toLowerCase(Locale.ROOT));
        }

        @Override
        public void onMutedSpeakAttempt(UUID playerId) {
            attempts.add(playerId);
        }

        @Override
        public void onUnconsentedSpeakAttempt(UUID playerId) {
            unconsentedAttempts.add(playerId);
        }
    }

    static final class RecordingSink implements VoiceAudioSink {
        final List<String> calls = new ArrayList<>();
        final List<String> groups = new ArrayList<>();

        @Override
        public void voiceGroup(UUID playerId, @Nullable UUID groupId) {
            groups.add(playerId + " " + groupId);
        }

        @Override
        public void submitOpus(UUID playerId, byte[] opus, int offset, int length) {
            calls.add("opus " + playerId + " " + length);
        }

        @Override
        public void speakingStopped(UUID playerId) {
            calls.add("stopped " + playerId);
        }

        @Override
        public void playerLeft(UUID playerId) {
            calls.add("left " + playerId);
        }
    }
}
