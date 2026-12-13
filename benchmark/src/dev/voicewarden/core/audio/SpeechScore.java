package dev.voicewarden.core.audio;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class SpeechScore {
    private int words;
    private int errors;
    private int dropped;
    private int hallucinations;
    private int falseHits;
    private int misses;
    private int positives;
    private int cases;
    private final List<Long> latency = new ArrayList<>();

    void add(String reference, String transcript, boolean expected, boolean hit, int segments, long ms) {
        cases++;
        if (expected) {
            positives++;
            if (!hit) {
                misses++;
            }
        } else if (hit) {
            falseHits++;
        }
        if (segments > 0) {
            latency.add(ms);
        }
        if (reference.isBlank()) {
            if (!transcript.isBlank()) {
                hallucinations++;
            }
            return;
        }
        if (segments == 0) {
            dropped++;
        }
        String[] target = tokens(reference);
        words += target.length;
        errors += distance(target, tokens(transcript));
    }

    private static String[] tokens(String text) {
        String normalized = text.toLowerCase(Locale.ROOT).replaceAll("['’]", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
        return normalized.isEmpty() ? new String[0] : normalized.split(" ");
    }

    static int distance(String[] target, String[] actual) {
        int[] row = new int[actual.length + 1];
        for (int j = 0; j < row.length; j++) {
            row[j] = j;
        }
        for (String word : target) {
            int diagonal = row[0]++;
            for (int j = 1; j < row.length; j++) {
                int previous = row[j];
                row[j] = word.equals(actual[j - 1]) ? diagonal : 1 + Math.min(diagonal, Math.min(previous, row[j - 1]));
                diagonal = previous;
            }
        }
        return row[actual.length];
    }

    String summary() {
        latency.sort(Long::compare);
        return String.join("\t", Integer.toString(cases), Integer.toString(words), Integer.toString(errors),
                words == 0 ? "-" : String.format(Locale.ROOT, "%.2f", 100.0 * errors / words),
                Integer.toString(dropped), Integer.toString(hallucinations), falseHits + "/" + (cases - positives),
                misses + "/" + positives, percentile(50), percentile(95));
    }

    private String percentile(int percent) {
        return latency.isEmpty() ? "-" : latency.get(Math.ceilDiv(latency.size() * percent, 100) - 1).toString();
    }
}
