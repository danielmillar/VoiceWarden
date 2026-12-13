package dev.voicewarden.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.voicewarden.core.ipc.IpcMessage;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class NonSpeechGuardTest {

    private static float[] fourNoteChime(double amp) {
        double[] notes = {440.0, 660.0, 880.0, 550.0};
        int noteLen = 180 * 16;
        float[] out = new float[notes.length * noteLen];
        for (int n = 0; n < notes.length; n++) {
            for (int i = 0; i < noteLen; i++) {
                double hann = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (noteLen - 1)));
                out[n * noteLen + i] = (float) (amp * hann * Math.sin(2.0 * Math.PI * notes[n] * i / 16_000.0));
            }
        }
        return out;
    }

    private static float[] broadbandFormantSpeech(int ms) {
        float[] out = new float[ms * 16];
        Random rng = new Random(7);
        for (int i = 0; i < out.length; i++) {
            double t = i / 16_000.0;
            double f0 = 135.0 + 25.0 * Math.sin(2.0 * Math.PI * 2.5 * t);
            double sample = 0.0;
            for (int h = 1; h <= 12; h++) {
                sample += (1.0 / (0.6 + 0.35 * h)) * Math.sin(2.0 * Math.PI * f0 * h * t);
            }
            sample += 0.25 * rng.nextGaussian();
            out[i] = (float) (0.08 * sample);
        }
        return out;
    }

    @Test
    void pureFourNoteChimeIsRejectedEvenWhenSileroAcceptsAndTaggerIsOff() {
        float[] chime = fourNoteChime(0.25);
        assertTrue(NonSpeechGuard.isPureToneSequence(chime));
        assertFalse(NonSpeechGuard.isPureToneSequence(broadbandFormantSpeech(800)));

        AtomicInteger decoded = new AtomicInteger();
        String result = SherpaOnnxSpeechEngine.gated(SpeechGate.OPEN, AudioTagger.NONE, chime, samples -> {
            decoded.incrementAndGet();
            return "Yeah, I would";
        }, () -> "");
        assertEquals("", result);
        assertEquals(0, decoded.get());
    }

    @Test
    void taggerGuardRejectsConfidentNonSpeechWhilePreservingSpeechOverMusicAndVocals() {
        AudioTagger.Output chimeTags = AudioTagger.Output.fromTags(List.of(
                new IpcMessage.AudioTag("Music", 0.64f),
                new IpcMessage.AudioTag("Synthesizer", 0.55f)));
        assertTrue(NonSpeechGuard.isConfidentNonSpeech(chimeTags));

        AudioTagger.Output speechTags = AudioTagger.Output.fromTags(List.of(
                new IpcMessage.AudioTag("Speech", 0.74f),
                new IpcMessage.AudioTag("Narration, monologue", 0.18f)));
        assertFalse(NonSpeechGuard.isConfidentNonSpeech(speechTags));

        AudioTagger.Output speechOverMusic = AudioTagger.Output.fromTags(List.of(
                new IpcMessage.AudioTag("Music", 0.72f),
                new IpcMessage.AudioTag("Speech", 0.22f)));
        assertFalse(NonSpeechGuard.isConfidentNonSpeech(speechOverMusic));

        AudioTagger.Output screamingOverMusic = AudioTagger.Output.fromTags(List.of(
                new IpcMessage.AudioTag("Music", 0.60f),
                new IpcMessage.AudioTag("Screaming", 0.25f)));
        assertFalse(NonSpeechGuard.isConfidentNonSpeech(screamingOverMusic));

        float[] broadband = broadbandFormantSpeech(600);
        AudioTagger fakeChimeTagger = new AudioTagger() {
            @Override
            public Output tag(float[] samples) {
                return chimeTags;
            }

            @Override
            public String describe() {
                return "fake-chime";
            }

            @Override
            public void close() {
            }
        };
        AtomicInteger decoded = new AtomicInteger();
        String gated = SherpaOnnxSpeechEngine.gated(SpeechGate.OPEN, fakeChimeTagger, broadband, samples -> {
            decoded.incrementAndGet();
            return "hallucination";
        }, () -> "");
        assertEquals("", gated);
        assertEquals(0, decoded.get());
    }
}
