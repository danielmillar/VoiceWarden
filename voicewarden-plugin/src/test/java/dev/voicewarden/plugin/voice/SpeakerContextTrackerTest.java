package dev.voicewarden.plugin.voice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.voicewarden.core.audio.RollingOpusBuffer;
import dev.voicewarden.core.audio.ShardedAudioPipeline;
import dev.voicewarden.core.config.TranscriptConfig;
import dev.voicewarden.core.moderation.ConversationLine;
import dev.voicewarden.core.moderation.TranscriptBuffer;
import dev.voicewarden.core.moderation.TranscriptEntry;
import dev.voicewarden.plugin.FakePlayers;
import dev.voicewarden.plugin.ManualScheduler;
import dev.voicewarden.plugin.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class SpeakerContextTrackerTest {

    private static final Instant START = Instant.parse("2026-11-24T12:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final TranscriptBuffer transcripts = TranscriptBuffer.withDefaults();
    private final SpeakerContextTracker tracker = new SpeakerContextTracker(transcripts, config(4), clock);
    private final UUID overworld = UUID.randomUUID();
    private final UUID nether = UUID.randomUUID();
    private final UUID subject = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();

    private static TranscriptConfig config(int lines) {
        return new TranscriptConfig(43_200, 500, lines, 60, 48);
    }

    @Test
    void playersWithinTheRadiusInTheSameWorldAreNearby() {
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 30, 70, 30);

        assertEquals(Map.of(peer, "Peer"), tracker.peersOf(subject, START));
    }

    @Test
    void theRadiusBoundaryIsInclusiveAndAnythingBeyondIsOutOfRange() {
        UUID edge = UUID.randomUUID();
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(edge, "Edge", overworld, 48, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 48.5, 64, 0);

        assertEquals(Map.of(edge, "Edge"), tracker.peersOf(subject, START));
    }

    @Test
    void theSameCoordinatesInAnotherWorldAreNotNearby() {
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", nether, 0, 64, 0);

        assertEquals(Map.of(), tracker.peersOf(subject, START));
    }

    @Test
    void sharingAVoiceGroupCountsAcrossWorldsAndDistance() {
        UUID party = UUID.randomUUID();
        UUID otherParty = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", nether, 9_000, 64, 9_000);
        tracker.updatePosition(stranger, "Stranger", nether, 9_000, 64, 9_000);
        tracker.observeGroup(subject, party);
        tracker.observeGroup(peer, party);
        tracker.observeGroup(stranger, otherParty);

        assertEquals(Map.of(peer, "Peer"), tracker.peersOf(subject, START));
    }

    @Test
    void leavingAGroupStopsCountingGroupMembers() {
        UUID party = UUID.randomUUID();
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", nether, 0, 64, 0);
        tracker.observeGroup(subject, party);
        tracker.observeGroup(peer, party);
        tracker.observeGroup(subject, null);

        assertEquals(Map.of(), tracker.peersOf(subject, START));
    }

    @Test
    void groupAndPositionUpdatesDoNotOverwriteEachOther() {
        UUID party = UUID.randomUUID();
        tracker.observeGroup(subject, party);
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", nether, 0, 64, 0);
        tracker.observeGroup(peer, party);
        tracker.updatePosition(peer, "Peer", nether, 5, 64, 5);

        assertEquals(Map.of(peer, "Peer"), tracker.peersOf(subject, START));
    }

    @Test
    void stalePeersAndAStaleSubjectAreIgnored() {
        tracker.updatePosition(peer, "Peer", overworld, 1, 64, 1);
        clock.advance(Duration.ofSeconds(61));
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);

        assertEquals(Map.of(), tracker.peersOf(subject, clock.instant()));

        tracker.updatePosition(peer, "Peer", overworld, 1, 64, 1);
        assertEquals(Map.of(peer, "Peer"), tracker.peersOf(subject, clock.instant()));
        assertEquals(Map.of(), tracker.peersOf(subject, clock.instant().plusSeconds(61)));
    }

    @Test
    void forgottenPlayersAreNeitherSubjectsNorPeers() {
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 1, 64, 1);

        tracker.forget(peer);
        assertEquals(Map.of(), tracker.peersOf(subject, START));

        tracker.updatePosition(peer, "Peer", overworld, 1, 64, 1);
        tracker.forget(subject);
        assertEquals(Map.of(), tracker.peersOf(subject, START));
        assertEquals(Map.of(), tracker.peersOf(UUID.randomUUID(), START));
    }

    @Test
    void conversationReturnsOnlyNearbyPeersLinesCappedAndChronological() {
        UUID far = UUID.randomUUID();
        clock.advance(Duration.ofSeconds(-55));
        for (int sec = 0; sec <= 55; sec += 5) {
            tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
            tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);
            tracker.updatePosition(far, "Far", overworld, 400, 64, 400);
            if (sec < 55) {
                clock.advance(Duration.ofSeconds(5));
            }
        }
        transcripts.append(subject, TranscriptEntry.clean(START.minusSeconds(3), "my own words"));
        transcripts.append(far, TranscriptEntry.clean(START.minusSeconds(4), "too far away"));
        for (int i = 0; i < 6; i++) {
            transcripts.append(peer, TranscriptEntry.clean(START.minusSeconds(50 - i * 5L), "peer " + i));
        }
        transcripts.append(peer, TranscriptEntry.clean(START.minusSeconds(120), "before the window"));

        List<ConversationLine> lines = tracker.recentConversation(subject, START, START);

        assertEquals(List.of("peer 2", "peer 3", "peer 4", "peer 5"), lines.stream().map(ConversationLine::text).toList());
        assertTrue(lines.stream().allMatch(line -> line.playerId().equals(peer) && line.playerName().equals("Peer")));
    }

    @Test
    void recentConversationIsAnchoredAtDetectionAndRunsUntilNow() {
        clock.advance(Duration.ofSeconds(-60));
        for (int sec = 0; sec <= 80; sec += 5) {
            tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
            tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);
            if (sec < 80) {
                clock.advance(Duration.ofSeconds(5));
            }
        }
        transcripts.append(peer, TranscriptEntry.clean(START.minusSeconds(55), "before detection"));
        transcripts.append(peer, TranscriptEntry.clean(START.plusSeconds(20), "while verifying"));

        List<ConversationLine> lines = tracker.recentConversation(subject, START, START.plusSeconds(30));

        assertEquals(List.of("before detection", "while verifying"), lines.stream().map(ConversationLine::text).toList());
    }

    @Test
    void historicalConversationDoesNotInferProximityFromFutureOnlyObservations() {
        transcripts.append(peer, TranscriptEntry.clean(START.minusSeconds(5), "before either player was tracked"));
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);

        List<ConversationLine> lines = tracker.conversation(subject, START.minusSeconds(30), START);

        assertEquals(List.of(), lines);
    }

    @Test
    void historicalConversationDoesNotBridgeLogoutAbsenceWhenPlayerRejoinsAtSameSpot() {
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);

        clock.advance(Duration.ofSeconds(5));
        tracker.forget(subject);
        tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);

        clock.advance(Duration.ofSeconds(10));
        tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);
        transcripts.append(peer, TranscriptEntry.clean(clock.instant(), "spoken while subject was offline"));

        clock.advance(Duration.ofSeconds(15));
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);
        transcripts.append(peer, TranscriptEntry.clean(clock.instant().plusSeconds(2), "spoken after subject rejoined"));

        List<ConversationLine> lines = tracker.conversation(subject, START, clock.instant().plusSeconds(5));

        assertEquals(List.of("spoken after subject rejoined"), lines.stream().map(ConversationLine::text).toList());
    }

    @Test
    void gradualMovementDoesNotRewriteHistoricalAnchorCoordinates() {
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 0, 64, 0);
        transcripts.append(peer, TranscriptEntry.clean(clock.instant(), "at spawn together"));

        for (int step = 1; step <= 60; step++) {
            clock.advance(Duration.ofSeconds(1));
            tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
            tracker.updatePosition(peer, "Peer", overworld, step, 64, 0);
        }
        transcripts.append(peer, TranscriptEntry.clean(clock.instant(), "sixty blocks away"));

        List<ConversationLine> lines = tracker.conversation(subject, START, clock.instant().plusSeconds(1));

        assertEquals(List.of("at spawn together"), lines.stream().map(ConversationLine::text).toList());
    }

    @Test
    void historicalConversationExcludesEarlierSpeechWhenPeerWasFarAwayOrInAnotherWorld() {
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", nether, 9_000, 64, 9_000);
        transcripts.append(peer, TranscriptEntry.clean(clock.instant().plusSeconds(10), "unrelated nether speech"));

        clock.advance(Duration.ofMinutes(8));
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 4, 64, 4);
        transcripts.append(peer, TranscriptEntry.clean(clock.instant().plusSeconds(10), "actual spawn conversation"));

        Instant end = clock.instant().plusSeconds(20);
        List<ConversationLine> lines = tracker.conversation(subject, START, end);

        assertEquals(List.of("actual spawn conversation"), lines.stream().map(ConversationLine::text).toList());
    }

    @Test
    void historicalConversationTracksGroupMembershipAndSurvivesPeerLogoutUntilPruned() {
        UUID party = UUID.randomUUID();
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", nether, 5_000, 64, 5_000);
        tracker.observeGroup(subject, party);
        tracker.observeGroup(peer, party);
        transcripts.append(peer, TranscriptEntry.clean(clock.instant().plusSeconds(5), "in same party"));

        clock.advance(Duration.ofMinutes(2));
        tracker.observeGroup(peer, null);
        transcripts.append(peer, TranscriptEntry.clean(clock.instant().plusSeconds(5), "after leaving party"));

        clock.advance(Duration.ofMinutes(1));
        tracker.forget(peer);

        List<ConversationLine> lines = tracker.conversation(subject, START, clock.instant());
        assertEquals(List.of("in same party"), lines.stream().map(ConversationLine::text).toList());
        assertEquals(Map.of(), tracker.peersOf(subject, clock.instant()));

        tracker.prune(START.plusSeconds(43_200 + 600));
        assertEquals(List.of(), tracker.conversation(subject, START, clock.instant()));
    }

    @Test
    void zeroContextLinesDisablesTheFeature() {
        tracker.updateConfig(config(0));
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", overworld, 2, 64, 2);
        transcripts.append(peer, TranscriptEntry.clean(START.minusSeconds(5), "hello"));

        assertEquals(Map.of(), tracker.peersOf(subject, START));
        assertEquals(List.of(), tracker.recentConversation(subject, START, START));
    }

    @Test
    void refreshReadsLocationsOnlyInsideEachPlayersEntityTask() {
        FakePlayers players = new FakePlayers();
        Player alex = players.join("Alex");
        World world = mock(World.class);
        when(world.getUID()).thenReturn(overworld);
        when(alex.getLocation()).thenReturn(new Location(world, 4, 64, 4));
        ManualScheduler scheduler = new ManualScheduler().deferEntity();

        tracker.refresh(players.onlinePlayers(), scheduler);

        verify(alex, never()).getLocation();
        assertEquals(1, scheduler.pending().size());
        scheduler.runPending();
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        assertEquals(Map.of(alex.getUniqueId(), "Alex"), tracker.peersOf(subject, START));
    }

    @Test
    void refreshDoesNothingWhileContextIsDisabled() {
        tracker.updateConfig(config(0));
        FakePlayers players = new FakePlayers();
        players.join("Alex");
        ManualScheduler scheduler = new ManualScheduler().deferEntity();

        tracker.refresh(players.onlinePlayers(), scheduler);

        assertTrue(scheduler.pending().isEmpty());
    }

    @Test
    void theAudioSinkForwardsAudioGroupsAndForgetsPlayersWhoLeave() {
        UUID party = UUID.randomUUID();
        Duration window = Duration.ofSeconds(45);
        RollingOpusBuffer recentAudio = new RollingOpusBuffer(window);
        VoiceAudioSink sink = VoiceAudioSink.of(mock(ShardedAudioPipeline.class), recentAudio, tracker, clock);
        tracker.updatePosition(subject, "Subject", overworld, 0, 64, 0);
        tracker.updatePosition(peer, "Peer", nether, 0, 64, 0);
        sink.voiceGroup(subject, party);
        sink.voiceGroup(peer, party);
        sink.submitOpus(peer, new byte[] {0, 1, 2, 3, 4}, 1, 3);
        assertEquals(Map.of(peer, "Peer"), tracker.peersOf(subject, START));
        assertArrayEquals(new byte[] {1, 2, 3}, recentAudio.snapshot(peer, window, clock.millis()).getFirst().data());

        sink.playerLeft(peer);
        assertEquals(Map.of(), tracker.peersOf(subject, START));
        assertTrue(recentAudio.snapshot(peer, window, clock.millis()).isEmpty());
    }
}
