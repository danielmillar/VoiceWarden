package dev.voicewarden.core.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.voicewarden.core.ipc.IpcMessage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AudioTagMonitorTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000ef");
    private static final Instant START = Instant.parse("2026-11-28T12:00:00Z");
    private static final short[] CLIP = new short[16_000];

    @Test
    void sustainedMusicTriggersOnceMinDurationIsReachedAndRespectsCooldown() {
        AudioTagMonitor monitor = new AudioTagMonitor(MusicSpamConfig.defaults());
        IpcMessage.AudioTagResult slice1 = new IpcMessage.AudioTagResult(
                PLAYER, 1L, 5_000, 0.84f, 0.08f, List.of(new IpcMessage.AudioTag("Music", 0.84f)), 20);
        IpcMessage.AudioTagResult slice2 = new IpcMessage.AudioTagResult(
                PLAYER, 1L, 5_000, 0.91f, 0.05f, List.of(new IpcMessage.AudioTag("Music", 0.91f)), 20);

        assertTrue(monitor.record(slice1, CLIP, START).isEmpty());
        List<AcousticAbuseEvent> events = monitor.record(slice2, CLIP, START.plusSeconds(5));
        assertEquals(1, events.size());
        AcousticAbuseEvent event = events.getFirst();
        assertEquals(AcousticAbuseEvent.Kind.MUSIC, event.kind());
        assertEquals(10_000, event.durationMs());
        assertEquals(2, event.hitCount());
        assertTrue(event.score() > 0.9);

        assertTrue(monitor.record(slice1, CLIP, START.plusSeconds(10)).isEmpty());
        assertTrue(monitor.record(slice2, CLIP, START.plusSeconds(15)).isEmpty(), "cooldown suppresses immediate re-trigger");
        assertTrue(monitor.record(slice1, CLIP, START.plusSeconds(26)).isEmpty());
        assertEquals(1, monitor.record(slice2, CLIP, START.plusSeconds(31)).size());
    }

    @Test
    void talkingOverBackgroundMusicDoesNotTrigger() {
        AudioTagMonitor monitor = new AudioTagMonitor(MusicSpamConfig.defaults());
        IpcMessage.AudioTagResult talkOverMusic = new IpcMessage.AudioTagResult(
                PLAYER, 2L, 5_000, 0.55f, 0.72f,
                List.of(new IpcMessage.AudioTag("Speech", 0.72f), new IpcMessage.AudioTag("Music", 0.55f)), 20);

        assertTrue(monitor.record(talkOverMusic, CLIP, START).isEmpty());
        assertTrue(monitor.record(talkOverMusic, CLIP, START.plusSeconds(5)).isEmpty());
        assertTrue(monitor.record(talkOverMusic, CLIP, START.plusSeconds(10)).isEmpty());
    }

    @Test
    void repeatedDisruptiveSoundEffectsTriggerSoundEffectEvent() {
        AudioTagMonitor monitor = new AudioTagMonitor(MusicSpamConfig.defaults());
        IpcMessage.AudioTagResult airhorn = new IpcMessage.AudioTagResult(
                PLAYER, 3L, 1_200, 0.05f, 0.02f,
                List.of(new IpcMessage.AudioTag("Air horn, truck horn", 0.82f)), 15);

        assertTrue(monitor.record(airhorn, CLIP, START).isEmpty());
        List<AcousticAbuseEvent> events = monitor.record(airhorn, CLIP, START.plusSeconds(4));
        assertEquals(1, events.size());
        AcousticAbuseEvent event = events.getFirst();
        assertEquals(AcousticAbuseEvent.Kind.SOUND_EFFECT, event.kind());
        assertEquals("Air horn, truck horn", event.detail());
        assertEquals(2, event.hitCount());
    }

    @Test
    void speechDominatedSliceDoesNotTriggerSoundEffect() {
        AudioTagMonitor monitor = new AudioTagMonitor(MusicSpamConfig.defaults());
        IpcMessage.AudioTagResult speechWithBackgroundHorn = new IpcMessage.AudioTagResult(
                PLAYER, 4L, 1_500, 0.05f, 0.72f,
                List.of(new IpcMessage.AudioTag("Speech", 0.72f),
                        new IpcMessage.AudioTag("Air horn, truck horn", 0.55f)), 15);

        assertTrue(monitor.record(speechWithBackgroundHorn, CLIP, START).isEmpty());
        assertTrue(monitor.record(speechWithBackgroundHorn, CLIP, START.plusSeconds(3)).isEmpty());
    }
}
