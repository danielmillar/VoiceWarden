package dev.voicewarden.core.audio;

import java.util.Optional;

public final class AudioFingerprint {

    public static final int FFT_SIZE = 512;
    public static final int HOP_SIZE = 160;
    public static final int MAX_SAMPLES = 8 * AudioFormat.SAMPLE_RATE_16K;
    private static final int BANDS = 16;
    private static final double FLOOR_RATIO = 1e-4;
    private static final double MIN_ACTIVE_FRAME_RATIO = 0.08;
    private static final double MIN_PEAK_FRAME_RMS = 600.0;
    private static final double MIN_AVERAGE_ACTIVE_RMS = 450.0;
    private static final double MIN_LENGTH_RATIO = 0.65;
    private static final int MIN_OVERLAP_FRAMES = 16;
    private static final int MAX_SLIDE_LAG = 40;

    private static final double[] HANN = buildHannWindow();
    private static final int[] BAND_EDGES = buildBandEdges();

    private final float[] features;
    private final int frameCount;
    private final int activeDurationMs;

    private AudioFingerprint(float[] features, int frameCount, int activeDurationMs) {
        this.features = features;
        this.frameCount = frameCount;
        this.activeDurationMs = activeDurationMs;
    }

    public static Optional<AudioFingerprint> compute(short[] pcm16k, int minClipMs) {
        if (pcm16k == null || pcm16k.length < FFT_SIZE) {
            return Optional.empty();
        }
        int limit = Math.min(pcm16k.length, MAX_SAMPLES);
        int totalFrames = (limit - FFT_SIZE) / HOP_SIZE + 1;
        if (totalFrames < MIN_OVERLAP_FRAMES) {
            return Optional.empty();
        }

        double[] frameRms = new double[totalFrames];
        double peakRms = 0.0;
        for (int f = 0; f < totalFrames; f++) {
            int start = f * HOP_SIZE;
            long sumSq = 0;
            for (int i = 0; i < FFT_SIZE; i++) {
                int s = pcm16k[start + i];
                sumSq += (long) s * s;
            }
            double rms = Math.sqrt((double) sumSq / FFT_SIZE);
            frameRms[f] = rms;
            if (rms > peakRms) {
                peakRms = rms;
            }
        }
        if (peakRms < MIN_PEAK_FRAME_RMS) {
            return Optional.empty();
        }

        double activeGate = Math.max(250.0, peakRms * MIN_ACTIVE_FRAME_RATIO);
        int firstActive = -1;
        int lastActive = -1;
        for (int f = 0; f < totalFrames; f++) {
            if (frameRms[f] >= activeGate) {
                if (firstActive < 0) {
                    firstActive = f;
                }
                lastActive = f;
            }
        }
        if (firstActive < 0) {
            return Optional.empty();
        }

        int activeCount = lastActive - firstActive + 1;
        int activeDurationMs = (activeCount * HOP_SIZE + (FFT_SIZE - HOP_SIZE)) / AudioFormat.SAMPLES_PER_MS_16K;
        if (activeDurationMs < minClipMs || activeCount < MIN_OVERLAP_FRAMES) {
            return Optional.empty();
        }

        double rmsSum = 0;
        for (int f = firstActive; f <= lastActive; f++) {
            rmsSum += frameRms[f];
        }
        if (rmsSum / activeCount < MIN_AVERAGE_ACTIVE_RMS) {
            return Optional.empty();
        }

        double[] raw = new double[activeCount * BANDS];
        double maxBandEnergy = 0.0;
        double[] re = new double[FFT_SIZE];
        double[] im = new double[FFT_SIZE];
        for (int idx = 0; idx < activeCount; idx++) {
            int start = (firstActive + idx) * HOP_SIZE;
            for (int i = 0; i < FFT_SIZE; i++) {
                re[i] = pcm16k[start + i] * HANN[i];
                im[i] = 0.0;
            }
            fft(re, im);
            int base = idx * BANDS;
            for (int b = 0; b < BANDS; b++) {
                int lo = BAND_EDGES[b];
                int hi = BAND_EDGES[b + 1];
                double energy = 0.0;
                for (int bin = lo; bin < hi; bin++) {
                    energy += re[bin] * re[bin] + im[bin] * im[bin];
                }
                double meanEnergy = energy / Math.max(1, hi - lo);
                raw[base + b] = meanEnergy;
                if (meanEnergy > maxBandEnergy) {
                    maxBandEnergy = meanEnergy;
                }
            }
        }
        if (maxBandEnergy <= 0.0) {
            return Optional.empty();
        }

        double floor = maxBandEnergy * FLOOR_RATIO;
        double sum = 0.0;
        for (int i = 0; i < raw.length; i++) {
            double logVal = Math.log(Math.max(raw[i], floor) / floor);
            raw[i] = logVal;
            sum += logVal;
        }
        double mean = sum / raw.length;
        double normSq = 0.0;
        for (int i = 0; i < raw.length; i++) {
            raw[i] -= mean;
            normSq += raw[i] * raw[i];
        }
        if (normSq < 1e-6) {
            return Optional.empty();
        }

        float[] normalized = new float[raw.length];
        for (int i = 0; i < raw.length; i++) {
            normalized[i] = (float) raw[i];
        }
        return Optional.of(new AudioFingerprint(normalized, activeCount, activeDurationMs));
    }

    public int frameCount() {
        return frameCount;
    }

    public int activeDurationMs() {
        return activeDurationMs;
    }

    public double similarity(AudioFingerprint other) {
        int aLen = frameCount;
        int bLen = other.frameCount;
        int shorter = Math.min(aLen, bLen);
        int longer = Math.max(aLen, bLen);
        if (shorter < MIN_OVERLAP_FRAMES || (double) shorter / longer < MIN_LENGTH_RATIO) {
            return 0.0;
        }
        int minOverlap = Math.max(MIN_OVERLAP_FRAMES, shorter * 2 / 3);
        int maxLag = Math.min(MAX_SLIDE_LAG, Math.max(0, longer - minOverlap));
        double best = 0.0;
        float[] a = features;
        float[] b = other.features;
        for (int lag = -maxLag; lag <= maxLag; lag++) {
            int startA = Math.max(0, lag);
            int startB = Math.max(0, -lag);
            int overlap = Math.min(aLen - startA, bLen - startB);
            if (overlap < minOverlap) {
                continue;
            }
            int count = overlap * BANDS;
            int offA = startA * BANDS;
            int offB = startB * BANDS;
            double dot = 0.0;
            double normA = 0.0;
            double normB = 0.0;
            for (int i = 0; i < count; i++) {
                double va = a[offA + i];
                double vb = b[offB + i];
                dot += va * vb;
                normA += va * va;
                normB += vb * vb;
            }
            double denom = Math.sqrt(normA * normB);
            if (denom > 1e-6) {
                double cosine = dot / denom;
                if (cosine > best) {
                    best = cosine;
                }
            }
        }
        return Math.max(0.0, Math.min(1.0, best));
    }

    private static double[] buildHannWindow() {
        double[] window = new double[FFT_SIZE];
        for (int i = 0; i < FFT_SIZE; i++) {
            window[i] = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (FFT_SIZE - 1)));
        }
        return window;
    }

    private static int[] buildBandEdges() {
        int[] edges = new int[BANDS + 1];
        double minHz = 80.0;
        double maxHz = 4_000.0;
        double binHz = (double) AudioFormat.SAMPLE_RATE_16K / FFT_SIZE;
        double ratio = Math.pow(maxHz / minHz, 1.0 / BANDS);
        int prev = Math.max(1, (int) Math.round(minHz / binHz));
        edges[0] = prev;
        for (int b = 1; b <= BANDS; b++) {
            double hz = minHz * Math.pow(ratio, b);
            int bin = Math.min(FFT_SIZE / 2, Math.max(prev + 1, (int) Math.round(hz / binHz)));
            edges[b] = bin;
            prev = bin;
        }
        return edges;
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
