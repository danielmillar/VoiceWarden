package dev.voicewarden.core.audio;

import java.util.Arrays;

public final class FirDecimator3To1 {

    public static final int DEFAULT_TAPS = 95;
    public static final double DEFAULT_CUTOFF = 0.148;
    public static final double DEFAULT_KAISER_BETA = 5.0;

    private final float[] coefficients;
    private final int taps;
    private final int halfTaps;
    private final float[] history;
    private int position;
    private int phase;

    public FirDecimator3To1() {
        this(DEFAULT_TAPS, DEFAULT_CUTOFF);
    }

    public FirDecimator3To1(int taps, double normalizedCutoff) {
        if (taps < 3 || (taps & 1) == 0) {
            throw new IllegalArgumentException("FIR length must be odd and at least 3, got " + taps);
        }
        if (!(normalizedCutoff > 0.0 && normalizedCutoff < 0.5)) {
            throw new IllegalArgumentException("Cutoff must be in (0, 0.5) of the input rate, got " + normalizedCutoff);
        }
        this.taps = taps;
        this.halfTaps = taps / 2;
        this.coefficients = designLowPass(taps, normalizedCutoff);
        this.history = new float[taps * 2];
    }

    static float[] designLowPass(int taps, double cutoff) {
        double[] h = new double[taps];
        int mid = taps / 2;
        double denom = besselI0(DEFAULT_KAISER_BETA);
        double sum = 0.0;
        for (int n = 0; n < taps; n++) {
            int k = n - mid;
            double sinc = k == 0 ? 2.0 * cutoff : Math.sin(2.0 * Math.PI * cutoff * k) / (Math.PI * k);
            double r = (2.0 * n) / (taps - 1) - 1.0;
            double window = besselI0(DEFAULT_KAISER_BETA * Math.sqrt(Math.max(0.0, 1.0 - r * r))) / denom;
            h[n] = sinc * window;
            sum += h[n];
        }
        float[] out = new float[taps];
        for (int n = 0; n < taps; n++) {
            out[n] = (float) (h[n] / sum);
        }
        return out;
    }

    private static double besselI0(double x) {
        double sum = 1.0;
        double term = 1.0;
        double half = x * 0.5;
        for (int k = 1; k <= 25; k++) {
            double ratio = half / k;
            term *= ratio * ratio;
            sum += term;
            if (term < 1e-12 * sum) {
                break;
            }
        }
        return sum;
    }

    public int decimate(short[] input48k, int inputLength, short[] output16k) {
        return decimate(input48k, 0, inputLength, output16k, 0);
    }

    public int decimate(short[] input48k, int inputOffset, int inputLength, short[] output16k, int outputOffset) {
        int maxOut = outputLength(inputLength);
        if (outputOffset + maxOut > output16k.length) {
            throw new IllegalArgumentException("Output buffer holds " + (output16k.length - outputOffset)
                    + " samples but " + maxOut + " are needed");
        }
        float[] hist = history;
        float[] coeff = coefficients;
        int n = taps;
        int half = halfTaps;
        int pos = position;
        int ph = phase;
        int out = outputOffset;
        int end = inputOffset + inputLength;
        for (int i = inputOffset; i < end; i++) {
            float sample = input48k[i];
            hist[pos] = sample;
            hist[pos + n] = sample;
            pos++;
            if (pos == n) {
                pos = 0;
            }
            ph++;
            if (ph == AudioFormat.DECIMATION_FACTOR) {
                ph = 0;
                float acc = coeff[half] * hist[pos + half];
                int last = pos + n - 1;
                for (int t = 0; t < half; t++) {
                    acc += coeff[t] * (hist[pos + t] + hist[last - t]);
                }
                output16k[out++] = clampToShort(acc);
            }
        }
        position = pos;
        phase = ph;
        return out - outputOffset;
    }

    public int outputLength(int inputLength) {
        return (phase + inputLength) / AudioFormat.DECIMATION_FACTOR;
    }

    public void reset() {
        Arrays.fill(history, 0f);
        position = 0;
        phase = 0;
    }

    public int taps() {
        return taps;
    }

    float[] coefficients() {
        return coefficients.clone();
    }

    private static short clampToShort(float value) {
        int rounded = Math.round(value);
        if (rounded > Short.MAX_VALUE) {
            return Short.MAX_VALUE;
        }
        if (rounded < Short.MIN_VALUE) {
            return Short.MIN_VALUE;
        }
        return (short) rounded;
    }
}
