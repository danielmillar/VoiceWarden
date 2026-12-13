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

    private static short[] coloredRoomNoiseBurst(int ms, double scale, long seed) {
        short[] out = new short[ms * AudioFormat.SAMPLES_PER_MS_16K];
        Random rng = new Random(seed);
        double lp = 0.0;
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            lp = 0.90 * lp + 0.10 * rng.nextGaussian();
            double hum = 0.18 * Math.sin(2.0 * Math.PI * 60.0 * t) + 0.10 * Math.sin(2.0 * Math.PI * 120.0 * t);
            double env = Math.min(1.0, (double) i / 800.0) * Math.min(1.0, (double) (out.length - i) / 800.0);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(scale * env * (lp * 2.4 + hum))));
        }
        return out;
    }

    private static short[] spokenBeep(int ms, double basePitch, double f2Hz, double scale, long seed) {
        short[] out = new short[ms * AudioFormat.SAMPLES_PER_MS_16K];
        Random rng = new Random(seed);
        double phase = 0.0;
        double f2Phase = 0.0;
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            double frac = (double) i / out.length;
            double pitch = basePitch * (1.0 + 0.03 * Math.sin(2.0 * Math.PI * 1.4 * t + seed) - 0.04 * frac);
            phase += 2.0 * Math.PI * pitch / RATE;
            f2Phase += 2.0 * Math.PI * f2Hz / RATE;
            double env;
            double sample;
            if (frac < 0.08) {
                env = frac / 0.08;
                sample = 0.6 * Math.sin(phase) + 0.25 * rng.nextGaussian();
            } else if (frac > 0.88) {
                env = (1.0 - frac) / 0.12;
                sample = 0.35 * rng.nextGaussian();
            } else {
                env = 0.92 + 0.08 * Math.sin(Math.PI * frac);
                sample = Math.sin(phase) + 0.45 * Math.sin(2.0 * phase) + 0.35 * Math.sin(f2Phase)
                        + 0.06 * rng.nextGaussian();
            }
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(scale * env * sample / 1.8)));
        }
        return out;
    }

    private static short[] keyboardClicksOverRoomTone(int ms, long seed) {
        short[] out = coloredRoomNoiseBurst(ms, 900.0, seed);
        Random rng = new Random(seed ^ 0x51a7L);
        int[] clicks = new int[] {
                (int) (0.06 * ms) * AudioFormat.SAMPLES_PER_MS_16K,
                (int) (0.86 * ms) * AudioFormat.SAMPLES_PER_MS_16K
        };
        for (int pos : clicks) {
            for (int k = 0; k < 320 && pos + k < out.length; k++) {
                double decay = Math.exp(-k / 45.0);
                double click = 7_500.0 * decay * (rng.nextGaussian() * 0.7 + Math.sin(2.0 * Math.PI * 1_900.0 * k / RATE));
                out[pos + k] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, out[pos + k] + Math.round(click)));
            }
        }
        return out;
    }

    private static short[] breathBurst(int ms, double scale, long seed) {
        short[] out = new short[ms * AudioFormat.SAMPLES_PER_MS_16K];
        Random rng = new Random(seed);
        double lp = 0.0;
        double prev = 0.0;
        for (int i = 0; i < out.length; i++) {
            double white = rng.nextGaussian();
            lp = 0.72 * lp + 0.28 * white;
            double bp = lp - 0.85 * prev;
            prev = lp;
            double env = Math.sin(Math.PI * i / out.length);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(scale * env * bp * 3.2)));
        }
        return out;
    }

    private static short[] shortChimeSoundboardClip(int ms, double scale) {
        short[] out = new short[ms * AudioFormat.SAMPLES_PER_MS_16K];
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            double noteHz = t < (ms / 2000.0) ? 784.0 : 1_174.66;
            double localT = t < (ms / 2000.0) ? t : t - (ms / 2000.0);
            double env = Math.min(1.0, localT * 60.0) * Math.exp(-3.2 * localT);
            double sample = Math.sin(2.0 * Math.PI * noteHz * t)
                    + 0.40 * Math.sin(2.0 * Math.PI * (noteHz * 2.0) * t)
                    + 0.20 * Math.sin(2.0 * Math.PI * (noteHz * 3.0) * t);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(scale * env * sample / 1.6)));
        }
        return out;
    }

    @Test
    void repeatedShortSoundboardChimeThroughOpusStillTriggers() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        short[] play1 = roundTripOpus(shortChimeSoundboardClip(550, 7_500), 160);
        short[] play2 = roundTripOpus(shortChimeSoundboardClip(550, 6_000), 520);
        short[] play3 = roundTripOpus(shortChimeSoundboardClip(550, 8_500), 290);

        assertTrue(detector.processClip(play1, 10_000L).isEmpty());
        assertTrue(detector.processClip(play2, 18_000L).isEmpty());
        AcousticAbuseEvent event = detector.processClip(play3, 26_000L).orElseThrow();
        assertEquals(AcousticAbuseEvent.Kind.SOUNDBOARD_REPEAT, event.kind());
        assertEquals(3, event.hitCount());
    }

    @Test
    void repeatedColoredBackgroundNoiseAndRoomHumDoNotTrigger() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        for (int i = 0; i < 6; i++) {
            short[] clip = roundTripOpus(coloredRoomNoiseBurst(600 + (i % 2) * 80, 3_500.0, 100L + i), 150 + i * 40);
            assertTrue(detector.processClip(clip, 10_000L + i * 4_000L).isEmpty(),
                    "colored background noise false-positived on burst " + i);
        }
    }

    @Test
    void repeatedSpokenBeepInHumanVoiceDoesNotTrigger() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        int[] durations = {520, 610, 560, 640, 580};
        double[] pitches = {142.0, 149.0, 138.0, 146.0, 141.0};
        double[] f2s = {2_250.0, 2_340.0, 2_180.0, 2_290.0, 2_210.0};
        for (int i = 0; i < durations.length; i++) {
            short[] clip = roundTripOpus(spokenBeep(durations[i], pitches[i], f2s[i], 7_000.0, 200L + i), 120 + i * 60);
            assertTrue(detector.processClip(clip, 10_000L + i * 3_500L).isEmpty(),
                    "spoken 'BEEP' false-positived on repeat " + i);
        }
    }

    @Test
    void repeatedBreathBurstsAndKeyboardClicksDoNotTrigger() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        for (int i = 0; i < 5; i++) {
            short[] breath = roundTripOpus(breathBurst(580, 3_200.0, 300L + i), 140);
            assertTrue(detector.processClip(breath, 10_000L + i * 3_000L).isEmpty(),
                    "breath burst false-positived on repeat " + i);
        }
        SoundboardRepeatDetector keyboardDetector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        for (int i = 0; i < 5; i++) {
            short[] clicks = roundTripOpus(keyboardClicksOverRoomTone(620, 400L + i), 140);
            assertTrue(keyboardDetector.processClip(clicks, 10_000L + i * 3_000L).isEmpty(),
                    "keyboard clicks false-positived on repeat " + i);
        }
    }

    @Test
    void repeatedSameHumanWordWithNaturalTimingVariationDoesNotTrigger() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        double[] pitches = {155.0, 162.0, 149.0, 158.0, 152.0};
        double[] speeds = {1.00, 1.12, 0.92, 1.07, 0.96};
        int[] durations = {620, 560, 680, 590, 650};
        for (int i = 0; i < pitches.length; i++) {
            short[] word = roundTripOpus(humanWord(durations[i], pitches[i], speeds[i], 500L + i), 180 + i * 30);
            assertTrue(detector.processClip(word, 10_000L + i * 4_000L).isEmpty(),
                    "repeated human word false-positived on repeat " + i);
        }
    }

    @Test
    void repeatedTightSpokenBeepWithNearIdenticalDurationAndPitchDoesNotTrigger() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        int[] durations = {550, 565, 540, 560, 555};
        double[] pitches = {145.0, 148.0, 143.0, 146.5, 144.5};
        double[] f2s = {2_250.0, 2_270.0, 2_230.0, 2_260.0, 2_240.0};
        for (int i = 0; i < durations.length; i++) {
            short[] clip = roundTripOpus(spokenBeep(durations[i], pitches[i], f2s[i], 7_500.0, 700L + i), 180 + i * 25);
            assertTrue(detector.processClip(clip, 10_000L + i * 2_500L).isEmpty(),
                    "tight spoken 'BEEP' false-positived on repeat " + i);
        }
    }

    @Test
    void soundboardClipMixedWithMildRoomNoiseStillTriggers() {
        SoundboardRepeatDetector detector = new SoundboardRepeatDetector(PLAYER, SoundboardSpamConfig.defaults());
        for (int i = 0; i < 3; i++) {
            short[] clip = soundboardMemeClip(850, 7_500 + i * 600);
            short[] noise = coloredRoomNoiseBurst(850, 650.0, 900L + i);
            for (int s = 0; s < clip.length; s++) {
                clip[s] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, clip[s] + noise[s]));
            }
            short[] encoded = roundTripOpus(clip, 150 + i * 220);
            var event = detector.processClip(encoded, 10_000L + i * 8_000L);
            if (i < 2) {
                assertTrue(event.isEmpty());
            } else {
                assertTrue(event.isPresent(), "noisy soundboard clip failed to trigger on 3rd play");
                assertEquals(3, event.get().hitCount());
            }
        }
    }

    @Test
    void wideSeparationMarginBetweenRealSoundboardsAndFalsePositiveSources() {
        AudioFingerprint memeA = AudioFingerprint.compute(roundTripOpus(soundboardMemeClip(900, 7_000), 120), 350).orElseThrow();
        AudioFingerprint memeB = AudioFingerprint.compute(roundTripOpus(soundboardMemeClip(900, 9_500), 740), 350).orElseThrow();
        double memeSim = memeA.similarity(memeB);
        assertTrue(memeSim >= 0.88, "expected meme similarity >= 0.88, got " + memeSim);

        AudioFingerprint boomA = AudioFingerprint.compute(roundTripOpus(vineBoomClip(800, 8_000), 200), 350).orElseThrow();
        AudioFingerprint boomB = AudioFingerprint.compute(roundTripOpus(vineBoomClip(800, 7_200), 600), 350).orElseThrow();
        double boomSim = boomA.similarity(boomB);
        assertTrue(boomSim >= 0.88, "expected vine boom similarity >= 0.88, got " + boomSim);

        var noiseA = AudioFingerprint.compute(roundTripOpus(coloredRoomNoiseBurst(650, 3_500.0, 11L), 140), 350);
        var noiseB = AudioFingerprint.compute(roundTripOpus(coloredRoomNoiseBurst(650, 3_500.0, 22L), 190), 350);
        double noiseSim = (noiseA.isPresent() && noiseB.isPresent()) ? noiseA.get().similarity(noiseB.get()) : 0.0;
        assertTrue(noiseSim < 0.50, "expected colored room noise similarity < 0.50, got " + noiseSim);

        var beepA = AudioFingerprint.compute(roundTripOpus(spokenBeep(550, 145.0, 2_250.0, 7_500.0, 33L), 150), 350);
        var beepB = AudioFingerprint.compute(roundTripOpus(spokenBeep(565, 148.0, 2_270.0, 7_500.0, 44L), 210), 350);
        double beepSim = (beepA.isPresent() && beepB.isPresent()) ? beepA.get().similarity(beepB.get()) : 0.0;
        assertTrue(beepSim < 0.60, "expected tight spoken 'BEEP' similarity < 0.60, got " + beepSim);

        var breathA = AudioFingerprint.compute(roundTripOpus(breathBurst(580, 3_200.0, 55L), 140), 350);
        var breathB = AudioFingerprint.compute(roundTripOpus(breathBurst(580, 3_200.0, 66L), 180), 350);
        double breathSim = (breathA.isPresent() && breathB.isPresent()) ? breathA.get().similarity(breathB.get()) : 0.0;
        assertTrue(breathSim < 0.50, "expected breath burst similarity < 0.50, got " + breathSim);
    }

    @Test
    void threeMicOpensWithSteadySixtyHertzHumDoNotTriggerSoundboardRepeat() {
        short[] hum48k = TestSignals.sine(60, RATE_48K, 1_200 * AudioFormat.SAMPLES_PER_MS_48K, 1_500, 0);
        for (boolean opus : new boolean[] {false, true}) {
            TestSignals.RecordingSink sink = new TestSignals.RecordingSink();
            OpusAudioDecoder decoder = opus ? new ConcentusOpusAudioDecoder() : new TestSignals.PassThroughDecoder();
            PlayerAudioSession session = new PlayerAudioSession(PLAYER, AudioConfig.defaults(), decoder, sink,
                    new AtomicLong()::incrementAndGet, new PipelineCounters());
            PooledOpusFrame frame = new PooledOpusFrame(AudioConfig.DEFAULT_MAX_OPUS_FRAME_BYTES);
            long at = 10_000L;
            for (int play = 0; play < 3; play++) {
                if (opus) {
                    for (byte[] packet : TestSignals.encodeOpus(hum48k)) {
                        frame.fillOpus(PLAYER, packet, 0, packet.length, at);
                        session.onFrame(frame);
                        at += 20;
                    }
                } else {
                    for (int pos = 0; pos < hum48k.length; pos += AudioFormat.OPUS_FRAME_20MS_48K) {
                        int len = Math.min(AudioFormat.OPUS_FRAME_20MS_48K, hum48k.length - pos);
                        frame.fillPcm48k(PLAYER, hum48k, pos, len, at);
                        session.onFrame(frame);
                        at += 20;
                    }
                }
                frame.fillSpeakingStopped(PLAYER, at);
                session.onFrame(frame);
                at += 600;
            }
            session.close();
            assertTrue(sink.abuse.isEmpty(), "steady 60 Hz hum triggered soundboard repeat (opus=" + opus + "): " + sink.abuse);
        }
    }
}
