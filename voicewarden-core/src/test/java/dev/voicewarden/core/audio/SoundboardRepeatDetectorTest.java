package dev.voicewarden.core.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SoundboardRepeatDetectorTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000cd");
    private static final int RATE = AudioFormat.SAMPLE_RATE_16K;
    private static final int RATE_48K = AudioFormat.SAMPLE_RATE_48K;

    private static short[] soundboardMemeClip(int ms, double scale) {
        short[] out = new short[ms * AudioFormat.SAMPLES_PER_MS_16K];
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            double freq = 420.0 + 380.0 * Math.sin(2.0 * Math.PI * 3.5 * t) + 180.0 * Math.exp(-3.0 * t);
            double env = Math.min(1.0, t * 25.0) * (0.45 + 0.55 * Math.exp(-1.2 * t));
            double sample = Math.sin(2.0 * Math.PI * freq * t)
                    + 0.45 * Math.sin(2.0 * Math.PI * (freq * 1.5) * t + 0.6)
                    + 0.25 * Math.sin(2.0 * Math.PI * (freq * 2.3) * t);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(scale * env * sample / 1.7)));
        }
        return out;
    }

    private static short[] vineBoomClip(int ms, double scale) {
        short[] out = new short[ms * AudioFormat.SAMPLES_PER_MS_16K];
        Random rng = new Random(99);
        double phase = 0;
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            double f = 60.0 + 900.0 * Math.exp(-8.0 * t);
            phase += 2.0 * Math.PI * f / RATE;
            double env = Math.exp(-2.8 * t);
            double hit = Math.sin(phase) + 0.35 * Math.sin(2.3 * phase) + 0.2 * rng.nextGaussian() * Math.exp(-12.0 * t);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(scale * env * hit)));
        }
        return out;
    }

    private static short[] humanWord(int ms, double basePitch, double speed, long seed) {
        short[] out = new short[ms * AudioFormat.SAMPLES_PER_MS_16K];
        Random rng = new Random(seed);
        double phase = 0;
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            double u = t * speed;
            double pitch = basePitch * (1.0 + 0.25 * Math.sin(2.0 * Math.PI * 2.2 * u + seed % 5));
            phase += 2.0 * Math.PI * pitch / RATE;
            double env = Math.sin(Math.PI * i / out.length);
            double formant = Math.sin(phase) + 0.5 * Math.sin(2.0 * phase + u * 4.0)
                    + 0.3 * Math.sin(3.0 * phase + rng.nextDouble() * 0.2);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(6_500 * env * formant / 1.8)));
        }
        return out;
    }

    private static short[] roundTripOpus(short[] pcm16k, int leadSilenceSamples) {
        short[] padded = new short[leadSilenceSamples + pcm16k.length + 1_600];
        System.arraycopy(pcm16k, 0, padded, leadSilenceSamples, pcm16k.length);
        short[] pcm48k = new short[padded.length * 3];
        for (int i = 0; i < pcm48k.length; i++) {
            pcm48k[i] = padded[i / 3];
        }
        ConcentusOpusAudioDecoder decoder = new ConcentusOpusAudioDecoder();
        FirDecimator3To1 decimator = new FirDecimator3To1();
        short[] decodeBuf = new short[AudioFormat.MAX_FRAME_SAMPLES_48K];
        short[] decBuf = new short[AudioFormat.MAX_FRAME_SAMPLES_16K];
        List<short[]> chunks = new ArrayList<>();
        int total = 0;
        for (byte[] packet : TestSignals.encodeOpus(pcm48k)) {
            int decoded = decoder.decode(packet, 0, packet.length, decodeBuf);
            int produced = decimator.decimate(decodeBuf, 0, decoded, decBuf, 0);
            short[] copy = new short[produced];
            System.arraycopy(decBuf, 0, copy, 0, produced);
            chunks.add(copy);
            total += produced;
        }
        decoder.close();
        short[] result = new short[total];
        int pos = 0;
        for (short[] chunk : chunks) {
            System.arraycopy(chunk, 0, result, pos, chunk.length);
            pos += chunk.length;
        }
        return result;
    }

    @Test
    void repeatedSoundboardClipThroughOpusWithShiftedOffsetAndGainTriggersOnThirdPlay() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        short[] play1 = roundTripOpus(soundboardMemeClip(900, 7_000), 120);
        short[] play2 = roundTripOpus(soundboardMemeClip(900, 9_500), 940);
        short[] play3 = roundTripOpus(soundboardMemeClip(900, 6_000), 410);

        assertTrue(detector.processClip(play1, 10_000L).isEmpty());
        assertTrue(detector.processClip(play2, 20_000L).isEmpty());
        AcousticAbuseEvent event = detector.processClip(play3, 30_000L).orElseThrow();

        assertEquals(AcousticAbuseEvent.Kind.SOUNDBOARD_REPEAT, event.kind());
        assertEquals(3, event.hitCount());
        assertTrue(event.score() >= SoundboardSpamConfig.DEFAULT_SIMILARITY_THRESHOLD, "score " + event.score());
        assertTrue(event.pcm16k().length > 0);
    }

    @Test
    void repeatedPercussiveSoundEffectTriggersThroughOpus() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        short[] boom1 = roundTripOpus(vineBoomClip(800, 8_000), 200);
        short[] boom2 = roundTripOpus(vineBoomClip(800, 7_200), 600);
        short[] boom3 = roundTripOpus(vineBoomClip(800, 8_800), 330);

        assertTrue(detector.processClip(boom1, 5_000L).isEmpty());
        assertTrue(detector.processClip(boom2, 12_000L).isEmpty());
        AcousticAbuseEvent event = detector.processClip(boom3, 19_000L).orElseThrow();
        assertEquals(AcousticAbuseEvent.Kind.SOUNDBOARD_REPEAT, event.kind());
        assertEquals(3, event.hitCount());
    }

    @Test
    void differentClipsAndVariedHumanSpeechDoNotTrigger() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        assertTrue(detector.processClip(humanWord(650, 145, 1.0, 1), 10_000L).isEmpty());
        assertTrue(detector.processClip(humanWord(780, 195, 1.3, 2), 14_000L).isEmpty());
        assertTrue(detector.processClip(humanWord(560, 120, 0.85, 3), 18_000L).isEmpty());
        assertTrue(detector.processClip(humanWord(900, 230, 1.15, 4), 22_000L).isEmpty());
        assertTrue(detector.processClip(vineBoomClip(800, 8_000), 26_000L).isEmpty());
        assertTrue(detector.processClip(soundboardMemeClip(900, 7_000), 30_000L).isEmpty());
    }

    @Test
    void expiredPlaysOutsideTheWindowDoNotTrigger() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        short[] clip = soundboardMemeClip(850, 7_500);

        assertTrue(detector.processClip(clip, 1_000L).isEmpty());
        assertTrue(detector.processClip(clip, 70_000L).isEmpty());
        assertTrue(detector.processClip(clip, 140_000L).isEmpty());
    }

    @Test
    void sessionDetectsRepeatedNormalVolumeSoundboardThroughOpus() {
        TestSignals.RecordingSink sink = new TestSignals.RecordingSink();
        PlayerAudioSession session = new PlayerAudioSession(PLAYER, AudioConfig.defaults(),
                new ConcentusOpusAudioDecoder(), sink, new AtomicLong()::incrementAndGet, new PipelineCounters());
        short[] clip16k = soundboardMemeClip(850, 7_500);
        short[] clip48k = new short[clip16k.length * 3];
        for (int i = 0; i < clip48k.length; i++) {
            clip48k[i] = clip16k[i / 3];
        }
        PooledOpusFrame frame = new PooledOpusFrame(AudioConfig.DEFAULT_MAX_OPUS_FRAME_BYTES);
        long at = 10_000L;
        for (int play = 0; play < 3; play++) {
            for (byte[] packet : TestSignals.encodeOpus(clip48k)) {
                frame.fillOpus(PLAYER, packet, 0, packet.length, at);
                session.onFrame(frame);
                at += 20;
            }
            frame.fillSpeakingStopped(PLAYER, at);
            session.onFrame(frame);
            at += 1_500;
        }
        session.close();

        assertEquals(1, sink.abuse.size(), sink.abuse.toString());
        assertEquals(AcousticAbuseEvent.Kind.SOUNDBOARD_REPEAT, sink.abuse.getFirst().kind());
        assertEquals(3, sink.abuse.getFirst().hitCount());
    }
}
