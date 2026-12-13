package dev.voicewarden.core.moderation;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TranscriptAlignment {

    public static final int MAX_TOKENS = 256;

    public record AlignedSpan(int startIndex, int endIndex) {
    }

    private record PositionedToken(String text, int startIndex, int endIndex) {
    }

    private static final Pattern APOSTROPHES = Pattern.compile("[‘’ʼ`´]");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}']+");
    private static final Pattern WORD_SPAN = Pattern.compile("[\\p{L}\\p{N}']+");
    private static final Pattern EDGE_APOSTROPHES = Pattern.compile("(^'+|'+$)");
    private static final int MIN_STEM_LENGTH = 3;
    private static final int MIN_CLIPPED_G_LENGTH = 5;
    private static final Set<String> INFLECTIONS = Set.of("s", "es", "ed", "ing", "in");
    private static final Set<String> DOUBLING_INFLECTIONS = Set.of("ed", "ing", "in");

    private static final Map<String, String> CONTRACTIONS = Map.ofEntries(
            Map.entry("won't", "will not"), Map.entry("wont", "will not"),
            Map.entry("can't", "can not"), Map.entry("cant", "can not"), Map.entry("cannot", "can not"),
            Map.entry("shan't", "shall not"), Map.entry("ain't", "is not"),
            Map.entry("dont", "do not"), Map.entry("doesnt", "does not"), Map.entry("didnt", "did not"),
            Map.entry("isnt", "is not"), Map.entry("arent", "are not"), Map.entry("wasnt", "was not"),
            Map.entry("werent", "were not"), Map.entry("havent", "have not"), Map.entry("hasnt", "has not"),
            Map.entry("shouldnt", "should not"), Map.entry("wouldnt", "would not"), Map.entry("couldnt", "could not"),
            Map.entry("im", "i am"), Map.entry("youre", "you are"), Map.entry("theyre", "they are"),
            Map.entry("ive", "i have"), Map.entry("youve", "you have"), Map.entry("youll", "you will"),
            Map.entry("gonna", "going to"), Map.entry("wanna", "want to"), Map.entry("gotta", "got to"));

    private static final Map<String, String> SUFFIX_CONTRACTIONS = Map.of(
            "n't", " not", "'re", " are", "'m", " am", "'ll", " will", "'ve", " have", "'d", " would");

    private TranscriptAlignment() {
    }

    public static String normalize(String text) {
        return String.join(" ", tokens(text));
    }

    public static List<String> tokens(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String s = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        s = APOSTROPHES.matcher(s).replaceAll("'");
        List<String> out = new ArrayList<>();
        for (String raw : NON_WORD.split(s)) {
            String word = EDGE_APOSTROPHES.matcher(raw).replaceAll("");
            if (word.isEmpty()) {
                continue;
            }
            for (String expanded : expand(word).split(" ")) {
                if (!expanded.isEmpty() && out.size() < MAX_TOKENS) {
                    out.add(expanded);
                }
            }
        }
        return out;
    }

    public static boolean sameWord(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        if (a.length() < MIN_STEM_LENGTH || b.length() < MIN_STEM_LENGTH) {
            return false;
        }
        return inflectionOf(a, b) || inflectionOf(b, a) || droppedG(a, b) || droppedG(b, a);
    }

    public static int alignedMatches(List<String> primary, List<String> verifier) {
        int n = primary.size();
        int m = verifier.size();
        int[][] best = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                int score = Math.max(best[i + 1][j], best[i][j + 1]);
                String p = primary.get(i);
                String v = verifier.get(j);
                if (sameWord(p, v)) {
                    score = Math.max(score, 1 + best[i + 1][j + 1]);
                }
                if (j + 1 < m && sameWord(p, v + verifier.get(j + 1))) {
                    score = Math.max(score, 1 + best[i + 1][j + 2]);
                }
                if (i + 1 < n && sameWord(p + primary.get(i + 1), v)) {
                    score = Math.max(score, 2 + best[i + 2][j + 1]);
                }
                best[i][j] = score;
            }
        }
        return best[0][0];
    }

    public static boolean matchesAllTokens(String phrase, String verifierText) {
        List<String> primary = tokens(phrase);
        List<String> verifier = tokens(verifierText);
        return !primary.isEmpty() && !verifier.isEmpty() && alignedMatches(primary, verifier) == primary.size();
    }

    public static Optional<AlignedSpan> findAlignedSpan(String phrase, String text) {
        List<String> primary = tokens(phrase);
        List<PositionedToken> verifier = positionedTokens(text);
        if (primary.isEmpty() || verifier.isEmpty()) {
            return Optional.empty();
        }
        int n = primary.size();
        int m = verifier.size();
        for (int start = 0; start < m; start++) {
            int endExclusive = matchContiguous(primary, verifier, 0, start, new int[n + 1][m + 1]);
            if (endExclusive > start) {
                return Optional.of(new AlignedSpan(
                        verifier.get(start).startIndex(),
                        verifier.get(endExclusive - 1).endIndex()));
            }
        }
        return Optional.empty();
    }

    private static int matchContiguous(
            List<String> primary, List<PositionedToken> verifier, int i, int j, int[][] memo) {
        int n = primary.size();
        int m = verifier.size();
        if (i == n) {
            return j;
        }
        if (j >= m) {
            return -1;
        }
        int cached = memo[i][j];
        if (cached != 0) {
            return cached == -2 ? -1 : cached;
        }
        String p = primary.get(i);
        String v = verifier.get(j).text();
        int result = -1;
        if (sameWord(p, v)) {
            result = matchContiguous(primary, verifier, i + 1, j + 1, memo);
        }
        if (result < 0 && j + 1 < m && sameWord(p, v + verifier.get(j + 1).text())) {
            result = matchContiguous(primary, verifier, i + 1, j + 2, memo);
        }
        if (result < 0 && i + 1 < n && sameWord(p + primary.get(i + 1), v)) {
            result = matchContiguous(primary, verifier, i + 2, j + 1, memo);
        }
        memo[i][j] = result < 0 ? -2 : result;
        return result;
    }

    private static List<PositionedToken> positionedTokens(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<PositionedToken> out = new ArrayList<>();
        StringBuilder normalizedChars = new StringBuilder(text.length());
        int[] starts = new int[text.length() * 4 + 1];
        int[] ends = new int[text.length() * 4 + 1];
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int charLen = Character.charCount(cp);
            String raw = new String(Character.toChars(cp));
            String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            nfkc = APOSTROPHES.matcher(nfkc).replaceAll("'");
            for (int k = 0; k < nfkc.length(); k++) {
                int pos = normalizedChars.length();
                if (pos >= starts.length) {
                    starts = java.util.Arrays.copyOf(starts, starts.length * 2);
                    ends = java.util.Arrays.copyOf(ends, ends.length * 2);
                }
                normalizedChars.append(nfkc.charAt(k));
                starts[pos] = i;
                ends[pos] = i + charLen;
            }
            i += charLen;
        }
        String normalized = normalizedChars.toString();
        Matcher matcher = WORD_SPAN.matcher(normalized);
        while (matcher.find() && out.size() < MAX_TOKENS) {
            int rawStart = matcher.start();
            int rawEnd = matcher.end();
            while (rawStart < rawEnd && normalized.charAt(rawStart) == '\'') {
                rawStart++;
            }
            while (rawEnd > rawStart && normalized.charAt(rawEnd - 1) == '\'') {
                rawEnd--;
            }
            if (rawStart >= rawEnd) {
                continue;
            }
            String word = normalized.substring(rawStart, rawEnd);
            int origStart = starts[rawStart];
            int origEnd = ends[rawEnd - 1];
            for (String expanded : expand(word).split(" ")) {
                if (!expanded.isEmpty() && out.size() < MAX_TOKENS) {
                    out.add(new PositionedToken(expanded, origStart, origEnd));
                }
            }
        }
        return out;
    }

    private static String expand(String word) {
        String known = CONTRACTIONS.get(word);
        if (known != null) {
            return known;
        }
        for (Map.Entry<String, String> suffix : SUFFIX_CONTRACTIONS.entrySet()) {
            if (word.endsWith(suffix.getKey()) && word.length() > suffix.getKey().length()) {
                return word.substring(0, word.length() - suffix.getKey().length()) + suffix.getValue();
            }
        }
        if (word.endsWith("'s") && word.length() > 2) {
            return word.substring(0, word.length() - 2);
        }
        String plain = word.replace("'", "");
        return CONTRACTIONS.getOrDefault(plain, plain);
    }

    private static boolean inflectionOf(String base, String form) {
        if (!form.startsWith(base)) {
            return irregularInflection(base, form);
        }
        String suffix = form.substring(base.length());
        if (suffix.equals("d") && base.endsWith("e")) {
            return true;
        }
        if (INFLECTIONS.contains(suffix)) {
            return !(DOUBLING_INFLECTIONS.contains(suffix) && isShortClosedSyllable(base));
        }
        char last = base.charAt(base.length() - 1);
        return suffix.length() > 1 && suffix.charAt(0) == last && DOUBLING_INFLECTIONS.contains(suffix.substring(1));
    }

    private static boolean isShortClosedSyllable(String word) {
        return word.length() == MIN_STEM_LENGTH
                && !isVowel(word.charAt(0))
                && isVowel(word.charAt(1))
                && !isVowel(word.charAt(2))
                && "wxy".indexOf(word.charAt(2)) < 0;
    }

    private static boolean isVowel(char c) {
        return "aeiou".indexOf(c) >= 0;
    }

    private static boolean irregularInflection(String base, String form) {
        String stem = base.substring(0, base.length() - 1);
        if (base.endsWith("e")) {
            return form.equals(stem + "ing") || form.equals(stem + "in");
        }
        if (base.endsWith("y")) {
            return form.equals(stem + "ies") || form.equals(stem + "ied");
        }
        return false;
    }

    private static boolean droppedG(String clipped, String full) {
        return clipped.length() >= MIN_CLIPPED_G_LENGTH && clipped.endsWith("in") && full.equals(clipped + "g");
    }
}
