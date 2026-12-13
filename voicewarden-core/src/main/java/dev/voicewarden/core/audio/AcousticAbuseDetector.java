package dev.voicewarden.core.audio;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class AcousticAbuseDetector {

    public static final int BLOCK_MS = 10;
    public static final int BLOCK_SAMPLES = BLOCK_MS * AudioFormat.SAMPLES_PER_MS_16K;
    public static final double MIN_HOT_COVERAGE = 0.8;
    public static final int CAPTURE_LEAD_MS = 1_000;
    public static final long MAX_FRAME_GAP_MS = 250L;
    public static final int HARSH_NOISE_MIN_MS = 2_000;
    public static final double HARSH_NOISE_RMS_RATIO = 0.72;
    public static final int HARSH_NOISE_MIN_CROSSINGS_PER_BLOCK = 28;

    private static final byte CLIPPED = 1;
    private static final byte LOUD = 2;
    private static final int MAX_BURST_GAP_BLOCKS = 3;
    private static final double DC_BLOCKER_R = 0.995;
    private static final long NEVER = Long.MIN_VALUE;

    private record HotBurst(long endMs, int durationMs, double peakRms, double clippingRatio) {
    }

    private final UUID playerId;
    private final Deque<HotBurst> recentBursts = new ArrayDeque<>();
    private MicSpamConfig config;
    private int windowBlocks;
    private int requiredHotBlocks;
    private int clippedSamplesPerHotBlock;
    private double loudMeanSquare;
    private double harshMeanSquare;
    private int harshWindowBlocks;
    private int burstMinBlocks;
    private byte[] blockFlags = new byte[0];
    private int[] blockClipped = new int[0];
    private double[] blockMeanSquare = new double[0];
    private short[] capture = new short[0];
    private int blockHead;
    private int blocksFilled;
    private int hotBlocks;
    private double pendingSumSquares;
    private int pendingClipped;
    private int pendingCrossings;
    private boolean pendingPrevPositive;
    private boolean pendingHasPrev;
    private int pendingSamples;
    private double dcPrevX;
    private double dcPrevY;
    private boolean dcInitialized;
    private int harshStreakBlocks;
    private double harshPeakMeanSquare;
    private long harshClipped;
    private int burstHotBlocks;
    private int burstGapBlocks;
    private double burstPeakMeanSquare;
    private long burstClipped;
    private int burstTotalBlocks;
    private int captureWrite;
    private int captureFilled;
    private long lastSeenMs = NEVER;
    private long lastTriggerMs = NEVER;

    public AcousticAbuseDetector(UUID playerId, MicSpamConfig config) {
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        reconfigure(config);
    }

    public void reconfigure(MicSpamConfig newConfig) {
        config = Objects.requireNonNull(newConfig, "newConfig");
        if (config.enabled()) {
            windowBlocks = Math.ceilDiv(config.minDurationMs(), BLOCK_MS);
            requiredHotBlocks = (int) Math.ceil(windowBlocks * MIN_HOT_COVERAGE);
            clippedSamplesPerHotBlock = (int) Math.ceil(config.clippingRatio() * BLOCK_SAMPLES);
            loudMeanSquare = config.rmsThreshold() * config.rmsThreshold();
            double harshRms = config.rmsThreshold() * HARSH_NOISE_RMS_RATIO;
            harshMeanSquare = harshRms * harshRms;
            harshWindowBlocks = Math.ceilDiv(HARSH_NOISE_MIN_MS, BLOCK_MS);
            burstMinBlocks = Math.ceilDiv(config.burstMinDurationMs(), BLOCK_MS);
            blockFlags = new byte[windowBlocks];
            blockClipped = new int[windowBlocks];
            blockMeanSquare = new double[windowBlocks];
            capture = new short[(Math.max(windowBlocks, harshWindowBlocks) * BLOCK_MS + CAPTURE_LEAD_MS) * AudioFormat.SAMPLES_PER_MS_16K];
        } else {
            windowBlocks = 0;
            harshWindowBlocks = 0;
            burstMinBlocks = 0;
            blockFlags = new byte[0];
            blockClipped = new int[0];
            blockMeanSquare = new double[0];
            capture = new short[0];
        }
        recentBursts.clear();
        reset();
    }

    public Optional<AcousticAbuseEvent> process(short[] pcm16k, int offset, int length, long nowMs) {
        if (!config.enabled() || length <= 0) {
            return Optional.empty();
        }
        AcousticAbuseEvent event = null;
        if (lastSeenMs != NEVER && nowMs - lastSeenMs > MAX_FRAME_GAP_MS) {
            event = finishBurst(lastSeenMs);
            resetActiveWindow();
        }
        lastSeenMs = nowMs;
        writeCapture(pcm16k, offset, length);
        int clipLevel = config.clippingSampleThreshold();
        int end = offset + length;
        for (int i = offset; i < end; i++) {
            int sample = pcm16k[i];
            if (!dcInitialized) {
                dcPrevX = sample;
                dcPrevY = 0.0;
                dcInitialized = true;
            }
            double ac = sample - dcPrevX + DC_BLOCKER_R * dcPrevY;
            dcPrevX = sample;
            dcPrevY = ac;
            pendingSumSquares += ac * ac;
            if (Math.abs(sample) >= clipLevel) {
                pendingClipped++;
            }
            boolean positive = ac >= 0.0;
            if (pendingHasPrev && positive != pendingPrevPositive) {
                pendingCrossings++;
            }
            pendingPrevPositive = positive;
            pendingHasPrev = true;
            if (++pendingSamples == BLOCK_SAMPLES) {
                AcousticAbuseEvent burstEvent = closeBlock(nowMs);
                if (event == null && blocksFilled == windowBlocks && hotBlocks >= requiredHotBlocks && !coolingDown(nowMs)) {
                    event = buildEvent();
                    lastTriggerMs = nowMs;
                    clearBlocks();
                    clearBurstStreak();
                    recentBursts.clear();
                } else if (event == null && harshStreakBlocks >= harshWindowBlocks && !coolingDown(nowMs)) {
                    event = buildHarshNoiseEvent();
                    lastTriggerMs = nowMs;
                    clearBlocks();
                    clearBurstStreak();
                    recentBursts.clear();
                } else if (event == null && burstEvent != null) {
                    event = burstEvent;
                }
            }
        }
        return Optional.ofNullable(event);
    }

    public Optional<AcousticAbuseEvent> onSpeakingStopped(long nowMs) {
        if (!config.enabled()) {
            resetActiveWindow();
            return Optional.empty();
        }
        long timestamp = nowMs > 0 ? nowMs : (lastSeenMs != NEVER ? lastSeenMs : 0L);
        AcousticAbuseEvent event = finishBurst(timestamp);
        resetActiveWindow();
        return Optional.ofNullable(event);
    }

    public void reset() {
        resetActiveWindow();
        recentBursts.clear();
    }

    private void resetActiveWindow() {
        clearBlocks();
        clearBurstStreak();
        dcPrevX = 0.0;
        dcPrevY = 0.0;
        dcInitialized = false;
        captureWrite = 0;
        captureFilled = 0;
        lastSeenMs = NEVER;
    }

    private boolean coolingDown(long nowMs) {
        return lastTriggerMs != NEVER && nowMs - lastTriggerMs < config.cooldownSeconds() * 1000L;
    }

    private AcousticAbuseEvent closeBlock(long nowMs) {
        double meanSquare = pendingSumSquares / BLOCK_SAMPLES;
        byte flags = 0;
        if (pendingClipped >= clippedSamplesPerHotBlock && meanSquare >= 1.0) {
            flags |= CLIPPED;
        }
        if (meanSquare >= loudMeanSquare) {
            flags |= LOUD;
        }
        if (blocksFilled == windowBlocks) {
            if (blockFlags[blockHead] != 0) {
                hotBlocks--;
            }
        } else {
            blocksFilled++;
        }
        blockFlags[blockHead] = flags;
        blockClipped[blockHead] = pendingClipped;
        blockMeanSquare[blockHead] = meanSquare;
        if (flags != 0) {
            hotBlocks++;
        }
        blockHead = blockHead + 1 == windowBlocks ? 0 : blockHead + 1;

        if (meanSquare >= harshMeanSquare && pendingCrossings >= HARSH_NOISE_MIN_CROSSINGS_PER_BLOCK) {
            harshStreakBlocks++;
            harshPeakMeanSquare = Math.max(harshPeakMeanSquare, meanSquare);
            harshClipped += pendingClipped;
        } else {
            harshStreakBlocks = 0;
            harshPeakMeanSquare = 0;
            harshClipped = 0;
        }

        AcousticAbuseEvent burstEvent = null;
        if (flags != 0) {
            burstHotBlocks++;
            burstTotalBlocks += burstGapBlocks + 1;
            burstGapBlocks = 0;
            burstPeakMeanSquare = Math.max(burstPeakMeanSquare, meanSquare);
            burstClipped += pendingClipped;
        } else if (burstHotBlocks > 0) {
            burstGapBlocks++;
            if (burstGapBlocks > MAX_BURST_GAP_BLOCKS) {
                burstEvent = finishBurst(nowMs);
            }
        }

        pendingSumSquares = 0;
        pendingClipped = 0;
        pendingCrossings = 0;
        pendingHasPrev = false;
        pendingSamples = 0;
        return burstEvent;
    }

    private AcousticAbuseEvent finishBurst(long nowMs) {
        if (burstHotBlocks < burstMinBlocks || burstHotBlocks >= windowBlocks) {
            clearBurstStreak();
            return null;
        }
        int durationMs = burstHotBlocks * BLOCK_MS;
        double peakRms = Math.sqrt(burstPeakMeanSquare);
        double clippingRatio = burstTotalBlocks > 0
                ? (double) burstClipped / ((long) burstTotalBlocks * BLOCK_SAMPLES)
                : 0.0;
        clearBurstStreak();
        if (nowMs == NEVER) {
            return null;
        }
        long cutoff = nowMs - config.burstWindowSeconds() * 1000L;
        while (!recentBursts.isEmpty() && recentBursts.peekFirst().endMs() < cutoff) {
            recentBursts.pollFirst();
        }
        recentBursts.addLast(new HotBurst(nowMs, durationMs, peakRms, clippingRatio));
        if (recentBursts.size() < config.burstCount() || coolingDown(nowMs)) {
            return null;
        }
        int count = recentBursts.size();
        int totalMs = 0;
        double maxRms = 0;
        double maxClip = 0;
        for (HotBurst burst : recentBursts) {
            totalMs += burst.durationMs();
            maxRms = Math.max(maxRms, burst.peakRms());
            maxClip = Math.max(maxClip, burst.clippingRatio());
        }
        recentBursts.clear();
        lastTriggerMs = nowMs;
        return new AcousticAbuseEvent(
                playerId,
                AcousticAbuseEvent.Kind.BURST_SPAM,
                maxRms,
                maxClip,
                totalMs,
                captured(Math.min(captureFilled, (windowBlocks * BLOCK_MS + CAPTURE_LEAD_MS) * AudioFormat.SAMPLES_PER_MS_16K)),
                count,
                0.0,
                count + " bursts in " + config.burstWindowSeconds() + "s");
    }

    private AcousticAbuseEvent buildEvent() {
        long clipped = 0;
        double peakMeanSquare = 0;
        int clippedBlocks = 0;
        for (int i = 0; i < windowBlocks; i++) {
            clipped += blockClipped[i];
            peakMeanSquare = Math.max(peakMeanSquare, blockMeanSquare[i]);
            if ((blockFlags[i] & CLIPPED) != 0) {
                clippedBlocks++;
            }
        }
        AcousticAbuseEvent.Kind kind = clippedBlocks * 2 >= hotBlocks
                ? AcousticAbuseEvent.Kind.CLIPPING
                : AcousticAbuseEvent.Kind.LOUDNESS;
        double clippingRatio = (double) clipped / ((long) windowBlocks * BLOCK_SAMPLES);
        int captureSamples = Math.min(captureFilled, (windowBlocks * BLOCK_MS + CAPTURE_LEAD_MS) * AudioFormat.SAMPLES_PER_MS_16K);
        return new AcousticAbuseEvent(playerId, kind, Math.sqrt(peakMeanSquare), clippingRatio, windowBlocks * BLOCK_MS, captured(captureSamples));
    }

    private AcousticAbuseEvent buildHarshNoiseEvent() {
        int durationMs = harshStreakBlocks * BLOCK_MS;
        double clippingRatio = (double) harshClipped / ((long) harshStreakBlocks * BLOCK_SAMPLES);
        int captureSamples = Math.min(captureFilled, (harshWindowBlocks * BLOCK_MS + CAPTURE_LEAD_MS) * AudioFormat.SAMPLES_PER_MS_16K);
        return new AcousticAbuseEvent(
                playerId,
                AcousticAbuseEvent.Kind.LOUDNESS,
                Math.sqrt(harshPeakMeanSquare),
                clippingRatio,
                durationMs,
                captured(captureSamples),
                1,
                0.0,
                "sustained harsh noise");
    }

    private void clearBlocks() {
        blockHead = 0;
        blocksFilled = 0;
        hotBlocks = 0;
        pendingSumSquares = 0;
        pendingClipped = 0;
        pendingCrossings = 0;
        pendingHasPrev = false;
        pendingSamples = 0;
        harshStreakBlocks = 0;
        harshPeakMeanSquare = 0;
        harshClipped = 0;
    }

    private void clearBurstStreak() {
        burstHotBlocks = 0;
        burstGapBlocks = 0;
        burstPeakMeanSquare = 0;
        burstClipped = 0;
        burstTotalBlocks = 0;
    }

    private void writeCapture(short[] pcm, int offset, int length) {
        int capacity = capture.length;
        int src = offset;
        int remaining = length;
        if (remaining > capacity) {
            src += remaining - capacity;
            remaining = capacity;
        }
        captureFilled = Math.min(capacity, captureFilled + remaining);
        while (remaining > 0) {
            int run = Math.min(remaining, capacity - captureWrite);
            System.arraycopy(pcm, src, capture, captureWrite, run);
            captureWrite = captureWrite + run == capacity ? 0 : captureWrite + run;
            src += run;
            remaining -= run;
        }
    }

    private short[] captured(int count) {
        short[] out = new short[count];
        int start = captureWrite - count;
        if (start < 0) {
            start += capture.length;
        }
        int first = Math.min(count, capture.length - start);
        System.arraycopy(capture, start, out, 0, first);
        System.arraycopy(capture, 0, out, first, count - first);
        return out;
    }
}
