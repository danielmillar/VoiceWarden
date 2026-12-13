package dev.voicewarden.plugin.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.voicewarden.core.config.MutesConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import su.plo.slib.api.entity.player.McPlayer;
import su.plo.voice.api.addon.AddonsLoader;
import su.plo.voice.api.event.EventBus;
import su.plo.voice.api.event.EventPriority;
import su.plo.voice.api.server.PlasmoVoiceServer;
import su.plo.voice.api.server.audio.line.ServerSourceLine;
import su.plo.voice.api.server.audio.line.ServerSourceLineManager;
import su.plo.voice.api.server.audio.source.ServerAudioSource;
import su.plo.voice.api.server.event.audio.source.PlayerSpeakEndEvent;
import su.plo.voice.api.server.event.audio.source.PlayerSpeakEvent;
import su.plo.voice.api.server.event.audio.source.ServerSourceCreatedEvent;
import su.plo.voice.api.server.event.connection.UdpPacketSendEvent;
import su.plo.voice.api.server.player.VoicePlayer;
import su.plo.voice.proto.packets.tcp.serverbound.PlayerAudioEndPacket;
import su.plo.voice.proto.packets.udp.serverbound.PlayerAudioPacket;

class PlasmoVoiceAdapterTest {

    private final UUID speaker = UUID.randomUUID();
    private final SimpleVoiceChatAdapterTest.FakeGate gate = new SimpleVoiceChatAdapterTest.FakeGate();
    private final SimpleVoiceChatAdapterTest.RecordingSink sink = new SimpleVoiceChatAdapterTest.RecordingSink();

    private final AddonsLoader addons = mock(AddonsLoader.class);

    private PlasmoVoiceAdapter activeAdapter() {
        return activeAdapter(false, null);
    }

    private PlasmoVoiceAdapter activeAdapter(boolean blockListen, PlasmoVoiceServer server) {
        MutesConfig.Block block = new MutesConfig.Block(false, false, MutesConfig.GroupBlock.NONE, List.of(), blockListen);
        PlasmoVoiceAdapter adapter = new PlasmoVoiceAdapter(
                new VoicePacketPolicy(gate, new VoicePacketPolicy.Settings(block, true)), sink, Logger.getLogger("test"), addons, server);
        adapter.register();
        return adapter;
    }

    private VoicePlayer voicePlayer(UUID id) {
        VoicePlayer player = mock(VoicePlayer.class);
        McPlayer instance = mock(McPlayer.class);
        when(instance.getUuid()).thenReturn(id);
        when(player.getInstance()).thenReturn(instance);
        return player;
    }

    private PlayerSpeakEvent speak(UUID id, byte[] data) {
        return new PlayerSpeakEvent(voicePlayer(id), new PlayerAudioPacket(1L, data, UUID.randomUUID(), (short) 16, false));
    }

    private static ServerAudioSource<?> sourceWithFilterList(List<Predicate<? super VoicePlayer>> filters) {
        ServerAudioSource<?> source = mock(ServerAudioSource.class);
        when(source.getFilters()).thenReturn(filters);
        doAnswer(invocation -> {
            Predicate<? super VoicePlayer> filter = invocation.getArgument(0);
            if (filters.contains(filter)) {
                throw new IllegalArgumentException("Filter already exist");
            }
            filters.add(filter);
            return null;
        }).when(source).addFilter(any());
        doAnswer(invocation -> {
            filters.remove(invocation.getArgument(0));
            return null;
        }).when(source).removeFilter(any());
        return source;
    }

    @Test
    void addonRegistersSpeakHandlersAtLowestPriorityAndUsesSourceFilters() {
        PlasmoVoiceServer server = mock(PlasmoVoiceServer.class);
        EventBus bus = mock(EventBus.class);
        ServerSourceLineManager lines = mock(ServerSourceLineManager.class);
        ServerSourceLine line = mock(ServerSourceLine.class);
        List<Predicate<? super VoicePlayer>> existingFilters = new ArrayList<>();
        ServerAudioSource<?> existingSource = sourceWithFilterList(existingFilters);

        when(server.getEventBus()).thenReturn(bus);
        when(server.getSourceLineManager()).thenReturn(lines);
        when(lines.getLines()).thenReturn(List.of(line));
        when(line.getSources()).thenReturn(List.of(existingSource));

        PlasmoVoiceAdapter adapter = activeAdapter(true, server);
        adapter.onAddonInitialize();

        verify(bus).register(eq(adapter), eq(PlayerSpeakEvent.class), eq(EventPriority.LOWEST), any());
        verify(bus).register(eq(adapter), eq(PlayerSpeakEndEvent.class), eq(EventPriority.LOWEST), any());
        verify(bus).register(eq(adapter), eq(ServerSourceCreatedEvent.class), eq(EventPriority.HIGHEST), any());
        verify(bus, never()).register(eq(adapter), eq(UdpPacketSendEvent.class), any(), any());
        assertEquals(1, existingFilters.size());

        adapter.onSourceCreated(new ServerSourceCreatedEvent(existingSource));
        assertEquals(1, existingFilters.size());

        List<Predicate<? super VoicePlayer>> createdFilters = new ArrayList<>();
        ServerAudioSource<?> createdSource = sourceWithFilterList(createdFilters);
        adapter.onSourceCreated(new ServerSourceCreatedEvent(createdSource));
        assertEquals(1, createdFilters.size());

        UUID receiver = UUID.randomUUID();
        VoicePlayer listener = voicePlayer(receiver);
        Predicate<? super VoicePlayer> filter = createdFilters.getFirst();
        assertTrue(filter.test(listener));

        gate.noConsent.add(receiver);
        assertFalse(filter.test(listener));
        gate.noConsent.remove(receiver);
        assertTrue(filter.test(listener));

        gate.muted.add(receiver);
        assertFalse(filter.test(listener));

        adapter.unregister();
        assertTrue(filter.test(listener));

        adapter.register();
        assertFalse(filter.test(listener));

        adapter.close();
        assertTrue(existingFilters.isEmpty());
        verify(bus).unregister(adapter);
    }

    @Test
    void sourceFilterAllowsListenMutedPlayerWhenListenBlockingIsDisabled() {
        PlasmoVoiceServer server = mock(PlasmoVoiceServer.class);
        EventBus bus = mock(EventBus.class);
        when(server.getEventBus()).thenReturn(bus);

        PlasmoVoiceAdapter adapter = activeAdapter(false, server);
        adapter.onAddonInitialize();

        List<Predicate<? super VoicePlayer>> filters = new ArrayList<>();
        ServerAudioSource<?> source = sourceWithFilterList(filters);
        adapter.onSourceCreated(new ServerSourceCreatedEvent(source));

        UUID receiver = UUID.randomUUID();
        gate.muted.add(receiver);
        assertTrue(filters.getFirst().test(voicePlayer(receiver)));

        gate.noConsent.add(receiver);
        assertFalse(filters.getFirst().test(voicePlayer(receiver)));
    }

    @Test
    void addonShutdownDetachesFiltersFromExistingSources() {
        PlasmoVoiceServer server = mock(PlasmoVoiceServer.class);
        EventBus bus = mock(EventBus.class);
        ServerSourceLineManager lines = mock(ServerSourceLineManager.class);
        ServerSourceLine line = mock(ServerSourceLine.class);
        List<Predicate<? super VoicePlayer>> filters = new ArrayList<>();
        ServerAudioSource<?> source = sourceWithFilterList(filters);

        when(server.getEventBus()).thenReturn(bus);
        when(server.getSourceLineManager()).thenReturn(lines);
        when(lines.getLines()).thenReturn(List.of(line));
        when(line.getSources()).thenReturn(List.of(source));

        PlasmoVoiceAdapter adapter = activeAdapter(true, server);
        adapter.onAddonInitialize();
        assertEquals(1, filters.size());

        adapter.onAddonShutdown();
        assertTrue(filters.isEmpty());
    }

    @Test
    void alreadyCancelledSpeakEventsAreIgnored() {
        PlasmoVoiceAdapter adapter = activeAdapter();
        PlayerSpeakEvent event = speak(speaker, new byte[] {1, 2, 3});
        event.setCancelled(true);
        adapter.onSpeak(event);
        assertTrue(sink.calls.isEmpty());
        assertTrue(gate.attempts.isEmpty());

        PlayerSpeakEndEvent end = new PlayerSpeakEndEvent(voicePlayer(speaker), new PlayerAudioEndPacket(1L, UUID.randomUUID(), (short) 16));
        end.setCancelled(true);
        adapter.onSpeakEnd(end);
        assertTrue(sink.calls.isEmpty());
    }

    @Test
    void plasmoMutesBlockAllVoiceRegardlessOfSvcGranularSettings() {
        gate.muted.add(speaker);
        PlayerSpeakEvent event = speak(speaker, new byte[] {9, 9});
        activeAdapter().onSpeak(event);
        assertTrue(event.isCancelled());
        assertEquals(List.of(speaker), gate.attempts);
        assertTrue(sink.calls.isEmpty());
    }

    @Test
    void unmutedSpeechIsCapturedWithoutEncryption() {
        PlayerSpeakEvent event = speak(speaker, new byte[] {1, 2, 3});
        activeAdapter().onSpeak(event);
        assertFalse(event.isCancelled());
        assertEquals(List.of("opus " + speaker + " 3"), sink.calls);
    }

    @Test
    void bypassIsNotCapturedAndNotCancelled() {
        gate.bypass.add(speaker);
        PlayerSpeakEvent event = speak(speaker, new byte[] {1});
        activeAdapter().onSpeak(event);
        assertFalse(event.isCancelled());
        assertTrue(sink.calls.isEmpty());
    }

    @Test
    void missingConsentCancelsSpeechAndNotifiesPlayer() {
        gate.noConsent.add(speaker);
        PlasmoVoiceAdapter adapter = activeAdapter();
        PlayerSpeakEvent event = speak(speaker, new byte[] {1, 2});
        adapter.onSpeak(event);
        assertTrue(event.isCancelled());
        assertEquals(List.of(speaker), gate.unconsentedAttempts);
        assertTrue(sink.calls.isEmpty());

        PlayerSpeakEndEvent end = new PlayerSpeakEndEvent(voicePlayer(speaker), new PlayerAudioEndPacket(3L, UUID.randomUUID(), (short) 16));
        adapter.onSpeakEnd(end);
        assertFalse(end.isCancelled());
        assertTrue(sink.calls.isEmpty());
    }

    @Test
    void speakEndAllowsPlasmoVoiceCleanupAcrossMidUtteranceMuteAndUnmute() {
        PlasmoVoiceAdapter adapter = activeAdapter();
        UUID activationId = UUID.randomUUID();

        PlayerSpeakEvent start = new PlayerSpeakEvent(voicePlayer(speaker), new PlayerAudioPacket(1L, new byte[] {1, 2}, activationId, (short) 16, false));
        adapter.onSpeak(start);
        assertFalse(start.isCancelled());
        assertEquals(List.of("opus " + speaker + " 2"), sink.calls);

        gate.muted.add(speaker);
        PlayerSpeakEvent blocked = new PlayerSpeakEvent(voicePlayer(speaker), new PlayerAudioPacket(2L, new byte[] {3, 4}, activationId, (short) 16, false));
        adapter.onSpeak(blocked);
        assertTrue(blocked.isCancelled());

        PlayerSpeakEndEvent endWhileMuted = new PlayerSpeakEndEvent(voicePlayer(speaker), new PlayerAudioEndPacket(3L, activationId, (short) 16));
        adapter.onSpeakEnd(endWhileMuted);
        assertFalse(endWhileMuted.isCancelled());
        assertEquals(List.of("opus " + speaker + " 2"), sink.calls);

        gate.muted.remove(speaker);
        PlayerSpeakEvent resumed = new PlayerSpeakEvent(voicePlayer(speaker), new PlayerAudioPacket(4L, new byte[] {5}, activationId, (short) 16, false));
        adapter.onSpeak(resumed);
        assertFalse(resumed.isCancelled());

        PlayerSpeakEndEvent endAfterUnmute = new PlayerSpeakEndEvent(voicePlayer(speaker), new PlayerAudioEndPacket(5L, activationId, (short) 16));
        adapter.onSpeakEnd(endAfterUnmute);
        assertFalse(endAfterUnmute.isCancelled());
        assertEquals(List.of("opus " + speaker + " 2", "opus " + speaker + " 1", "stopped " + speaker), sink.calls);
    }

    @Test
    void addonIsLoadedOnceAndUnloadedOnClose() {
        PlasmoVoiceAdapter adapter = activeAdapter();
        adapter.unregister();
        adapter.register();
        verify(addons).load(adapter);
        adapter.close();
        verify(addons).unload(adapter);
    }

    @Test
    void inactiveAdapterIgnoresEvents() {
        gate.muted.add(speaker);
        PlasmoVoiceAdapter adapter = activeAdapter();
        adapter.unregister();
        PlayerSpeakEvent event = speak(speaker, new byte[] {1});
        adapter.onSpeak(event);
        assertFalse(event.isCancelled());
    }
}
