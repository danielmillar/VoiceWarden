package dev.voicewarden.engine;

import dev.voicewarden.core.ipc.IpcMessage;
import java.util.Locale;
import java.util.Set;

final class NonSpeechGuard {

    static final float MAX_VOCAL_SCORE_FOR_REJECTION = 0.08f;
    static final float MIN_NON_SPEECH_SCORE_FOR_REJECTION = 0.45f;

    private static final int FFT_SIZE = 512;
    private static final int HOP_SIZE = 256;
    private static final int MAX_EVALUATED_FRAMES = 200;
    private static final int MIN_ACTIVE_FRAMES = 4;
    private static final double MIN_ACTIVE_RMS = 0.005;
    private static final int PEAK_HALF_WIDTH_BINS = 2;
    private static final double PURE_TONE_PEAK_ENERGY_RATIO = 0.88;
    private static final double MIN_PURE_TONE_FRAME_FRACTION = 0.80;
    private static final double[] HANN = buildHann();

    private static final Set<String> VOCAL_LABELS = Set.of(
            "speech",
            "male speech, man speaking",
            "female speech, woman speaking",
            "child speech, kid speaking",
            "conversation",
            "narration, monologue",
            "babbling",
            "speech synthesizer",
            "shout",
            "bellow",
            "whoop",
            "yell",
            "screaming",
            "whispering",
            "laughter",
            "baby laughter",
            "giggle",
            "snicker",
            "chuckle, chortle",
            "crying, sobbing",
            "baby cry, infant cry",
            "whimper",
            "wail, moan",
            "sigh",
            "singing",
            "choir",
            "yodeling",
            "chant",
            "mantra",
            "male singing",
            "female singing",
            "child singing",
            "synthetic singing",
            "rapping",
            "humming",
            "groan",
            "grunt",
            "chatter",
            "cough",
            "throat clearing",
            "sneeze",
            "snort",
            "gasp",
            "pant",
            "cheering");

    private NonSpeechGuard() {
    }

    static boolean isConfidentNonSpeech(AudioTagger.Output output) {
        if (output == null || output.topTags().isEmpty()) {
            return false;
        }
        float maxVocal = output.speechScore();
        float maxNonSpeech = 0f;
        for (IpcMessage.AudioTag tag : output.topTags()) {
            String lower = tag.name().trim().toLowerCase(Locale.ROOT);
            if (isVocalLabel(lower)) {
                maxVocal = Math.max(maxVocal, tag.score());
            } else {
                maxNonSpeech = Math.max(maxNonSpeech, tag.score());
            }
        }
        if (maxVocal >= MAX_VOCAL_SCORE_FOR_REJECTION) {
            return false;
        }
        return Math.max(maxNonSpeech, output.musicScore()) >= MIN_NON_SPEECH_SCORE_FOR_REJECTION;
    }

    static boolean isPureToneSequence(float[] samples) {
        if (samples == null || samples.length < FFT_SIZE) {
            return false;
        }
        int totalFrames = (samples.length - FFT_SIZE) / HOP_SIZE + 1;
        int stride = Math.max(1, totalFrames / MAX_EVALUATED_FRAMES);
        int activeFrames = 0;
        int narrowbandFrames = 0;
        double[] re = new double[FFT_SIZE];
        double[] im = new double[FFT_SIZE];
        double[] power = new double[FFT_SIZE / 2];

        for (int f = 0; f < totalFrames; f += stride) {
            int start = f * HOP_SIZE;
            double sumSq = 0.0;
            for (int i = 0; i < FFT_SIZE; i++) {
                double s = samples[start + i];
                sumSq += s * s;
                re[i] = s * HANN[i];
                im[i] = 0.0;
            }
            if (Math.sqrt(sumSq / FFT_SIZE) < MIN_ACTIVE_RMS) {
                continue;
            }
            activeFrames++;
            fft(re, im);
            double totalEnergy = 0.0;
            int peakBin = 2;
            double peakPower = 0.0;
            for (int bin = 2; bin < FFT_SIZE / 2; bin++) {
                double p = re[bin] * re[bin] + im[bin] * im[bin];
                power[bin] = p;
                totalEnergy += p;
                if (p > peakPower) {
                    peakPower = p;
                    peakBin = bin;
                }
            }
            if (totalEnergy <= 1e-12) {
                continue;
            }
            int lo = Math.max(2, peakBin - PEAK_HALF_WIDTH_BINS);
            int hi = Math.min(FFT_SIZE / 2 - 1, peakBin + PEAK_HALF_WIDTH_BINS);
            double peakBandEnergy = 0.0;
            for (int bin = lo; bin <= hi; bin++) {
                peakBandEnergy += power[bin];
            }
            if (peakBandEnergy / totalEnergy >= PURE_TONE_PEAK_ENERGY_RATIO) {
                narrowbandFrames++;
            }
        }
        return activeFrames >= MIN_ACTIVE_FRAMES
                && (double) narrowbandFrames / activeFrames >= MIN_PURE_TONE_FRAME_FRACTION;
    }

    private static boolean isVocalLabel(String lower) {
        return AudioTagger.SPEECH_LABELS.contains(lower) || VOCAL_LABELS.contains(lower);
    }

    private static double[] buildHann() {
        double[] window = new double[FFT_SIZE];
        for (int i = 0; i < FFT_SIZE; i++) {
            window[i] = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (FFT_SIZE - 1)));
        }
        return window;
    }

    private static void fft(double[] re, double[] im) {
        int n = re.length;
        int j = 0;
        for (int i = 1; i < n; i++) {
            int bit = n >>> 1;
            while ((j & bit) != 0) {
                j ^= bit;
                bit >>>= 1;
            }
            j ^= bit;
            if (i < j) {
                double tr = re[i];
                re[i] = re[j];
                re[j] = tr;
                double ti = im[i];
                im[i] = im[j];
                im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >>> 1;
            double angle = -2.0 * Math.PI / len;
            double wStepRe = Math.cos(angle);
            double wStepIm = Math.sin(angle);
            for (int i = 0; i < n; i += len) {
                double wRe = 1.0;
                double wIm = 0.0;
                for (int k = 0; k < half; k++) {
                    int even = i + k;
                    int odd = even + half;
                    double oRe = re[odd] * wRe - im[odd] * wIm;
                    double oIm = re[odd] * wIm + im[odd] * wRe;
                    re[odd] = re[even] - oRe;
                    im[odd] = im[even] - oIm;
                    re[even] += oRe;
                    im[even] += oIm;
                    double nextRe = wRe * wStepRe - wIm * wStepIm;
                    wIm = wRe * wStepIm + wIm * wStepRe;
                    wRe = nextRe;
                }
            }
        }
    }
}
