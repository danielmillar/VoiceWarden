package dev.voicewarden.engine;

import dev.voicewarden.api.ConfirmationState;
import dev.voicewarden.core.moderation.TranscriptAlignment;
import java.util.List;

public final class DoubleCheckEvaluator {

    public static final int SHORT_PHRASE_TOKENS = 3;
    public static final double DEFAULT_LONG_COVERAGE = 0.75;
    static final int MAX_TOKENS = TranscriptAlignment.MAX_TOKENS;

    private final double longCoverage;

    public DoubleCheckEvaluator() {
        this(DEFAULT_LONG_COVERAGE);
    }

    public DoubleCheckEvaluator(double longCoverage) {
        if (longCoverage <= 0 || longCoverage > 1) {
            throw new IllegalArgumentException("longCoverage must be in (0, 1], got " + longCoverage);
        }
        this.longCoverage = longCoverage;
    }

    public ConfirmationState evaluate(String primaryTranscript, String verifierTranscript) {
        List<String> primary = TranscriptAlignment.tokens(primaryTranscript);
        List<String> verifier = TranscriptAlignment.tokens(verifierTranscript);
        if (primary.isEmpty() || verifier.isEmpty()) {
            return ConfirmationState.UNCONFIRMED;
        }
        int matched = TranscriptAlignment.alignedMatches(primary, verifier);
        int required = primary.size() <= SHORT_PHRASE_TOKENS
                ? primary.size()
                : (int) Math.ceil(primary.size() * longCoverage);
        return matched >= required ? ConfirmationState.CONFIRMED : ConfirmationState.UNCONFIRMED;
    }

    public ConfirmationState evaluatePhrase(String matchedPhrase, String verifierTranscript) {
        return TranscriptAlignment.matchesAllTokens(matchedPhrase, verifierTranscript)
                ? ConfirmationState.CONFIRMED
                : ConfirmationState.UNCONFIRMED;
    }

    public static String normalize(String text) {
        return TranscriptAlignment.normalize(text);
    }

    static List<String> tokens(String text) {
        return TranscriptAlignment.tokens(text);
    }

    static boolean sameWord(String a, String b) {
        return TranscriptAlignment.sameWord(a, b);
    }
}
