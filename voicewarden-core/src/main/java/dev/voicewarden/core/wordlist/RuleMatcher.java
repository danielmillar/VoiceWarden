package dev.voicewarden.core.wordlist;

import dev.voicewarden.api.FlagSeverity;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RuleMatcher {

    public static final Duration DEFAULT_REGEX_BUDGET = Duration.ofMillis(25);
    public static final String RULE_LANGUAGE_PREFIX = "rule:";

    private static final Comparator<WordMatch> MATCH_ORDER = Comparator.comparingInt(WordMatch::startIndex)
            .thenComparing(Comparator.comparingInt(WordMatch::endIndex).reversed())
            .thenComparing(WordMatch::word);

    private final AhoCorasickMatcher wordlistMatcher;
    private final List<ScopedWordRule> scopedWordRules;
    private final List<CompiledRegexRule> regexRules;
    private final Map<String, List<String>> ruleAllows;
    private final Map<String, List<Pattern>> ruleExcludes;
    private final long regexBudgetNanos;
    private final int activeRuleCount;
    private final int regexPatternCount;
    private final AliasRewriter aliasRewriter;

    private RuleMatcher(
            AhoCorasickMatcher wordlistMatcher,
            List<ScopedWordRule> scopedWordRules,
            List<CompiledRegexRule> regexRules,
            Map<String, List<String>> ruleAllows,
            Map<String, List<Pattern>> ruleExcludes,
            long regexBudgetNanos,
            int activeRuleCount,
            int regexPatternCount,
            AliasRewriter aliasRewriter) {
        this.wordlistMatcher = wordlistMatcher;
        this.scopedWordRules = scopedWordRules;
        this.regexRules = regexRules;
        this.ruleAllows = ruleAllows;
        this.ruleExcludes = ruleExcludes;
        this.regexBudgetNanos = regexBudgetNanos;
        this.activeRuleCount = activeRuleCount;
        this.regexPatternCount = regexPatternCount;
        this.aliasRewriter = aliasRewriter;
    }

    public static RuleMatcher empty() {
        return fromWordlist(AhoCorasickMatcher.empty());
    }

    public static RuleMatcher fromWordlist(AhoCorasickMatcher matcher) {
        return new RuleMatcher(Objects.requireNonNull(matcher, "matcher"), List.of(), List.of(), Map.of(), Map.of(),
                DEFAULT_REGEX_BUDGET.toNanos(), 0, 0, null);
    }

    public static RuleMatcher compile(ParsedWordlist wordlist, WordlistConfig config, ParsedRules rules) {
        return compile(wordlist, config, rules, DEFAULT_REGEX_BUDGET);
    }

    public static RuleMatcher compile(ParsedWordlist wordlist, WordlistConfig config, ParsedRules rules, Duration regexBudget) {
        Objects.requireNonNull(wordlist, "wordlist");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(rules, "rules");
        Objects.requireNonNull(regexBudget, "regexBudget");
        List<WordlistEntry> merged = new ArrayList<>(wordlist.entries());
        List<WordlistEntry> globalAllows = new ArrayList<>();
        for (WordlistEntry entry : wordlist.entries()) {
            if (entry.tier().isAllow()) {
                globalAllows.add(entry);
                String folded = foldApostrophes(entry.term());
                if (!folded.equals(entry.term())) {
                    WordlistEntry foldedEntry = new WordlistEntry(folded, WordlistTier.ALLOW, entry.language());
                    merged.add(foldedEntry);
                    globalAllows.add(foldedEntry);
                }
            }
        }
        Set<String> languages = new TreeSet<>(wordlist.languages());
        for (String allow : rules.allowlist()) {
            WordlistEntry entry = new WordlistEntry(allow, WordlistTier.ALLOW, "rules");
            merged.add(entry);
            globalAllows.add(entry);
            String folded = foldApostrophes(allow);
            if (!folded.equals(allow)) {
                WordlistEntry foldedEntry = new WordlistEntry(folded, WordlistTier.ALLOW, "rules");
                merged.add(foldedEntry);
                globalAllows.add(foldedEntry);
            }
        }
        List<ScopedWordRule> compiledScopedWords = new ArrayList<>();
        List<CompiledRegexRule> compiledRegex = new ArrayList<>();
        Map<String, List<String>> scopedAllows = new HashMap<>();
        Map<String, List<Pattern>> scopedExcludes = new HashMap<>();
        int enabledCount = 0;
        int totalRegex = 0;
        for (RuleDefinition rule : rules.enabledRules()) {
            enabledCount++;
            WordlistTier tier = tierFor(rule.severity());
            String source = RULE_LANGUAGE_PREFIX + rule.id();
            List<String> lowerAllows = rule.allow().stream()
                    .map(value -> value.toLowerCase(Locale.ROOT))
                    .toList();
            if (!lowerAllows.isEmpty()) {
                scopedAllows.put(source, lowerAllows);
            }
            List<Pattern> excludes = rule.excludeRegex().stream()
                    .map(raw -> Pattern.compile(raw, RulesParser.REGEX_FLAGS))
                    .toList();
            if (!excludes.isEmpty()) {
                scopedExcludes.put(source, excludes);
            }
            List<WordlistEntry> ruleEntries = new ArrayList<>(rule.words().size() + rule.phrases().size());
            for (String word : rule.words()) {
                ruleEntries.add(new WordlistEntry(word, tier, source));
            }
            for (String phrase : rule.phrases()) {
                ruleEntries.add(new WordlistEntry(phrase, tier, source));
                String folded = foldApostrophes(phrase);
                if (!folded.equals(phrase)) {
                    ruleEntries.add(new WordlistEntry(folded, tier, source));
                }
            }
            if (!ruleEntries.isEmpty()) {
                if (excludes.isEmpty()) {
                    merged.addAll(ruleEntries);
                } else {
                    List<WordlistEntry> scopedEntries = new ArrayList<>(globalAllows.size() + ruleEntries.size());
                    scopedEntries.addAll(globalAllows);
                    scopedEntries.addAll(ruleEntries);
                    AhoCorasickMatcher scopedMatcher = AhoCorasickMatcher.compile(
                            new ParsedWordlist(scopedEntries, languages, List.of()), config);
                    compiledScopedWords.add(new ScopedWordRule(source, scopedMatcher, excludes, lowerAllows));
                }
            }
            if (!rule.regex().isEmpty()) {
                List<CompiledPattern> patterns = new ArrayList<>(rule.regex().size());
                for (String raw : rule.regex()) {
                    patterns.add(new CompiledPattern(Pattern.compile(raw, RulesParser.REGEX_FLAGS), RegexPrefilter.analyze(raw)));
                    totalRegex++;
                }
                compiledRegex.add(new CompiledRegexRule(rule.id(), rule.severity(), patterns, excludes, lowerAllows));
            }
        }
        AhoCorasickMatcher unified = AhoCorasickMatcher.compile(new ParsedWordlist(merged, languages, wordlist.warnings()), config);
        AliasRewriter aliases = AliasRewriter.compile(rules.aliases(), config.caseSensitive());
        return new RuleMatcher(unified, List.copyOf(compiledScopedWords), List.copyOf(compiledRegex),
                Map.copyOf(scopedAllows), Map.copyOf(scopedExcludes),
                Math.max(1_000_000L, regexBudget.toNanos()), enabledCount, totalRegex, aliases);
    }

    public AhoCorasickMatcher wordlistMatcher() {
        return wordlistMatcher;
    }

    public int flaggedPatternCount() {
        int scoped = 0;
        for (ScopedWordRule rule : scopedWordRules) {
            scoped += rule.matcher.flaggedPatternCount();
        }
        return wordlistMatcher.flaggedPatternCount() + scoped;
    }

    public int allowPatternCount() {
        int scoped = 0;
        for (List<String> allows : ruleAllows.values()) {
            scoped += allows.size();
        }
        return wordlistMatcher.allowPatternCount() + scoped;
    }

    public int ruleCount() {
        return activeRuleCount;
    }

    public int regexPatternCount() {
        return regexPatternCount;
    }

    public int aliasCount() {
        return aliasRewriter == null ? 0 : aliasRewriter.size();
    }

    public WordlistMatchResult match(String text) {
        if (text == null || text.isEmpty()) {
            return WordlistMatchResult.EMPTY;
        }
        List<WordMatch> combined = matchCore(text);
        if (aliasRewriter != null) {
            RewrittenText rewritten = aliasRewriter.rewrite(text);
            if (rewritten != null) {
                List<WordMatch> aliasMatches = matchCore(rewritten.text);
                if (aliasMatches != null && !aliasMatches.isEmpty()) {
                    if (combined == null) {
                        combined = new ArrayList<>(aliasMatches.size());
                    }
                    for (WordMatch match : aliasMatches) {
                        int origStart = rewritten.starts[match.startIndex()];
                        int origEnd = rewritten.ends[match.endIndex() - 1];
                        WordMatch mapped = new WordMatch(match.word(), match.severity(), match.language(), origStart, origEnd);
                        if (!isAllowedForSource(text, mapped)
                                && !isSuppressed(text, mapped.language(), origStart, origEnd)
                                && !containsSameMatch(combined, mapped)) {
                            combined.add(mapped);
                        }
                    }
                }
            }
        }
        if (combined == null || combined.isEmpty()) {
            return WordlistMatchResult.EMPTY;
        }
        combined.sort(MATCH_ORDER);
        return WordlistMatchResult.of(combined);
    }

    private List<WordMatch> matchCore(String text) {
        WordlistMatchResult direct = wordlistMatcher.match(text);
        List<WordMatch> combined = null;
        if (direct.hasMatches()) {
            combined = new ArrayList<>(direct.matches().size());
            for (WordMatch match : direct.matches()) {
                if (!isAllowedForSource(text, match)) {
                    combined.add(match);
                }
            }
        }
        ApostropheFolded folded = hasInternalApostrophe(text) ? foldInternalApostrophes(text) : null;
        if (folded != null) {
            WordlistMatchResult foldedResult = wordlistMatcher.match(folded.text);
            if (foldedResult.hasMatches()) {
                if (combined == null) {
                    combined = new ArrayList<>(foldedResult.matches().size());
                }
                for (WordMatch match : foldedResult.matches()) {
                    int origStart = folded.starts[match.startIndex()];
                    int origEnd = folded.ends[match.endIndex() - 1];
                    WordMatch mapped = new WordMatch(match.word(), match.severity(), match.language(), origStart, origEnd);
                    if (!isAllowedForSource(text, mapped) && !containsSameMatch(combined, mapped)) {
                        combined.add(mapped);
                    }
                }
            }
        }
        Map<String, Boolean> excludedCache = scopedWordRules.isEmpty() || regexRules.isEmpty() ? null : new HashMap<>();
        if (!scopedWordRules.isEmpty()) {
            List<WordMatch> scopedMatches = matchScopedWordRules(text, folded, excludedCache);
            if (!scopedMatches.isEmpty()) {
                if (combined == null) {
                    combined = new ArrayList<>(scopedMatches);
                } else {
                    for (WordMatch match : scopedMatches) {
                        if (!containsSameMatch(combined, match)) {
                            combined.add(match);
                        }
                    }
                }
            }
        }
        if (!regexRules.isEmpty()) {
            List<WordMatch> regexMatches = matchRegexRules(text, excludedCache);
            if (!regexMatches.isEmpty()) {
                if (combined == null) {
                    combined = new ArrayList<>(regexMatches);
                } else {
                    for (WordMatch match : regexMatches) {
                        if (!containsSameMatch(combined, match)) {
                            combined.add(match);
                        }
                    }
                }
            }
        }
        return combined;
    }

    public boolean isSuppressed(String text, String source, int start, int end) {
        if (text == null || text.isEmpty() || start < 0 || end <= start || end > text.length()) {
            return false;
        }
        List<Pattern> excludes = source == null ? null : ruleExcludes.get(source);
        if (excludes != null && !excludes.isEmpty()
                && isExcludedByRule(text, excludes, System.nanoTime() + regexBudgetNanos)) {
            return true;
        }
        List<String> allows = source == null ? null : ruleAllows.get(source);
        if (allows != null && isAllowedByRule(text, start, end, allows)) {
            return true;
        }
        if (wordlistMatcher.isSpanAllowed(text, start, end)) {
            return true;
        }
        if (hasInternalApostrophe(text)) {
            ApostropheFolded folded = foldInternalApostrophes(text);
            int foldedStart = -1;
            int foldedEnd = -1;
            for (int i = 0; i < folded.text.length(); i++) {
                if (foldedStart < 0 && folded.ends[i] > start) {
                    foldedStart = i;
                }
                if (folded.starts[i] < end) {
                    foldedEnd = i + 1;
                }
            }
            if (foldedStart >= 0 && foldedEnd > foldedStart
                    && wordlistMatcher.isSpanAllowed(folded.text, foldedStart, foldedEnd)) {
                return true;
            }
        }
        return false;
    }

    private List<WordMatch> matchScopedWordRules(
            String text, ApostropheFolded folded, Map<String, Boolean> excludedCache) {
        List<WordMatch> hits = new ArrayList<>();
        for (ScopedWordRule rule : scopedWordRules) {
            List<WordMatch> ruleHits = null;
            WordlistMatchResult direct = rule.matcher.match(text);
            if (direct.hasMatches()) {
                ruleHits = new ArrayList<>(direct.matches().size());
                for (WordMatch match : direct.matches()) {
                    if (!isAllowedByRule(text, match.startIndex(), match.endIndex(), rule.allows)) {
                        ruleHits.add(match);
                    }
                }
            }
            if (folded != null) {
                WordlistMatchResult foldedResult = rule.matcher.match(folded.text);
                if (foldedResult.hasMatches()) {
                    if (ruleHits == null) {
                        ruleHits = new ArrayList<>(foldedResult.matches().size());
                    }
                    for (WordMatch match : foldedResult.matches()) {
                        int origStart = folded.starts[match.startIndex()];
                        int origEnd = folded.ends[match.endIndex() - 1];
                        WordMatch mapped = new WordMatch(match.word(), match.severity(), match.language(), origStart, origEnd);
                        if (!isAllowedByRule(text, origStart, origEnd, rule.allows) && !containsSameMatch(ruleHits, mapped)) {
                            ruleHits.add(mapped);
                        }
                    }
                }
            }
            if (ruleHits != null && !ruleHits.isEmpty()
                    && !isExcludedCached(rule.source, text, rule.excludes, System.nanoTime() + regexBudgetNanos, excludedCache)) {
                hits.addAll(ruleHits);
            }
        }
        return hits;
    }

    private List<WordMatch> matchRegexRules(String text, Map<String, Boolean> excludedCache) {
        String lower = text.toLowerCase(Locale.ROOT);
        boolean hasDigit = false;
        boolean hasDot = false;
        boolean hasAt = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
            } else if (c == '.') {
                hasDot = true;
            } else if (c == '@') {
                hasAt = true;
            }
        }
        List<WordMatch> hits = new ArrayList<>();
        for (CompiledRegexRule rule : regexRules) {
            List<WordMatch> ruleHits = null;
            long deadline = System.nanoTime() + regexBudgetNanos;
            for (CompiledPattern compiled : rule.patterns) {
                if (!compiled.prefilter.mightMatch(lower, hasDigit, hasDot, hasAt)) {
                    continue;
                }
                if (System.nanoTime() - deadline > 0L) {
                    break;
                }
                BudgetedCharSequence bounded = new BudgetedCharSequence(text, deadline);
                Matcher matcher = compiled.pattern.matcher(bounded);
                try {
                    while (matcher.find()) {
                        int start = matcher.start();
                        int end = matcher.end();
                        if (end <= start) {
                            continue;
                        }
                        if (isAllowedByRule(text, start, end, rule.allows)) {
                            continue;
                        }
                        if (ruleHits == null) {
                            ruleHits = new ArrayList<>();
                        }
                        String matchedText = text.substring(start, end);
                        ruleHits.add(new WordMatch(matchedText.toLowerCase(Locale.ROOT), rule.severity,
                                RULE_LANGUAGE_PREFIX + rule.id, start, end));
                    }
                } catch (BudgetedCharSequence.BudgetExceededException ignored) {
                    break;
                }
            }
            if (ruleHits != null
                    && !isExcludedCached(RULE_LANGUAGE_PREFIX + rule.id, text, rule.excludes, deadline, excludedCache)) {
                hits.addAll(ruleHits);
            }
        }
        return hits;
    }

    private boolean isExcludedCached(
            String source, String text, List<Pattern> excludes, long deadline, Map<String, Boolean> cache) {
        if (excludes.isEmpty()) {
            return false;
        }
        if (cache == null) {
            return isExcludedByRule(text, excludes, deadline);
        }
        Boolean cached = cache.get(source);
        if (cached != null) {
            return cached;
        }
        boolean excluded = isExcludedByRule(text, excludes, deadline);
        cache.put(source, excluded);
        return excluded;
    }

    private boolean isExcludedByRule(String text, List<Pattern> excludes, long deadline) {
        if (excludes.isEmpty()) {
            return false;
        }
        for (Pattern exclude : excludes) {
            if (System.nanoTime() - deadline > 0L) {
                return false;
            }
            try {
                if (exclude.matcher(new BudgetedCharSequence(text, deadline)).find()) {
                    return true;
                }
            } catch (BudgetedCharSequence.BudgetExceededException ignored) {
                return false;
            }
        }
        return false;
    }

    private boolean isAllowedForSource(String text, WordMatch match) {
        List<String> allows = ruleAllows.get(match.language());
        return allows != null && isAllowedByRule(text, match.startIndex(), match.endIndex(), allows);
    }

    private static boolean isAllowedByRule(String text, int start, int end, List<String> allows) {
        if (allows.isEmpty()) {
            return false;
        }
        int textLen = text.length();
        for (String allow : allows) {
            int allowLen = allow.length();
            if (allowLen == 0 || allowLen < end - start || allowLen > textLen) {
                continue;
            }
            int minStart = Math.max(0, end - allowLen);
            int maxStart = Math.min(start, textLen - allowLen);
            for (int pos = minStart; pos <= maxStart; pos++) {
                if (text.regionMatches(true, pos, allow, 0, allowLen)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean containsSameMatch(List<WordMatch> existing, WordMatch candidate) {
        for (WordMatch item : existing) {
            if (item.startIndex() == candidate.startIndex() && item.endIndex() == candidate.endIndex()
                    && item.severity().isAtLeast(candidate.severity())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInternalApostrophe(String text) {
        int len = text.length();
        for (int i = 1; i < len - 1; i++) {
            char c = text.charAt(i);
            if ((c == '\'' || c == '\u2019')
                    && Character.isLetter(text.charAt(i - 1))
                    && Character.isLetter(text.charAt(i + 1))) {
                return true;
            }
        }
        return false;
    }

    private static String foldApostrophes(String text) {
        return hasInternalApostrophe(text) ? foldInternalApostrophes(text).text : text;
    }

    private static ApostropheFolded foldInternalApostrophes(String text) {
        int len = text.length();
        StringBuilder sb = new StringBuilder(len);
        int[] starts = new int[len];
        int[] ends = new int[len];
        int size = 0;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if ((c == '\'' || c == '\u2019') && i > 0 && i + 1 < len
                    && Character.isLetter(text.charAt(i - 1))
                    && Character.isLetter(text.charAt(i + 1))) {
                if (size > 0) {
                    ends[size - 1] = i + 1;
                }
                continue;
            }
            sb.append(c);
            starts[size] = i;
            ends[size] = i + 1;
            size++;
        }
        return new ApostropheFolded(sb.toString(), starts, ends);
    }

    private static WordlistTier tierFor(FlagSeverity severity) {
        return switch (severity) {
            case MILD -> WordlistTier.PROFANITY;
            case MODERATE -> WordlistTier.MODERATE;
            case SEVERE -> WordlistTier.MUTE;
        };
    }

    private record ApostropheFolded(String text, int[] starts, int[] ends) {
    }

    private record RewrittenText(String text, int[] starts, int[] ends) {
    }

    private static final class AliasRewriter {
        private final Pattern combined;
        private final Map<String, String> variantToCanonical;
        private final boolean caseSensitive;

        private AliasRewriter(Pattern combined, Map<String, String> variantToCanonical, boolean caseSensitive) {
            this.combined = combined;
            this.variantToCanonical = variantToCanonical;
            this.caseSensitive = caseSensitive;
        }

        static AliasRewriter compile(Map<String, List<String>> aliases, boolean caseSensitive) {
            if (aliases == null || aliases.isEmpty()) {
                return null;
            }
            Map<String, String> map = new HashMap<>();
            List<String> variants = new ArrayList<>();
            for (Map.Entry<String, List<String>> entry : aliases.entrySet()) {
                String canonical = entry.getKey().strip();
                if (canonical.isEmpty()) {
                    continue;
                }
                for (String rawVariant : entry.getValue()) {
                    String variant = TextNormalizer.normalizeTerm(rawVariant, caseSensitive);
                    if (variant.isEmpty() || variant.equals(TextNormalizer.normalizeTerm(canonical, caseSensitive))) {
                        continue;
                    }
                    if (map.putIfAbsent(variant, canonical) == null) {
                        variants.add(variant);
                    }
                }
            }
            if (variants.isEmpty()) {
                return null;
            }
            variants.sort(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
            StringBuilder regex = new StringBuilder();
            for (int i = 0; i < variants.size(); i++) {
                if (i > 0) {
                    regex.append('|');
                }
                String[] words = variants.get(i).split(" ");
                for (int w = 0; w < words.length; w++) {
                    if (w > 0) {
                        regex.append("\\s+");
                    }
                    regex.append(Pattern.quote(words[w]));
                }
            }
            int flags = caseSensitive ? 0 : RulesParser.REGEX_FLAGS;
            return new AliasRewriter(Pattern.compile(regex.toString(), flags), Map.copyOf(map), caseSensitive);
        }

        int size() {
            return variantToCanonical.size();
        }

        RewrittenText rewrite(String text) {
            Matcher matcher = combined.matcher(text);
            StringBuilder out = null;
            int[] starts = null;
            int[] ends = null;
            int outLen = 0;
            int cursor = 0;
            while (matcher.find()) {
                int mStart = matcher.start();
                int mEnd = matcher.end();
                if (!WordBoundaries.isWholeWord(text, mStart, mEnd)) {
                    continue;
                }
                String normalized = TextNormalizer.normalizeTerm(text.substring(mStart, mEnd), caseSensitive);
                String canonical = variantToCanonical.get(normalized);
                if (canonical == null) {
                    continue;
                }
                if (out == null) {
                    out = new StringBuilder(text.length() + 16);
                    starts = new int[text.length() + 32];
                    ends = new int[text.length() + 32];
                }
                for (int i = cursor; i < mStart; i++) {
                    if (outLen == starts.length) {
                        starts = Arrays.copyOf(starts, starts.length * 2);
                        ends = Arrays.copyOf(ends, ends.length * 2);
                    }
                    out.append(text.charAt(i));
                    starts[outLen] = i;
                    ends[outLen] = i + 1;
                    outLen++;
                }
                for (int i = 0; i < canonical.length(); i++) {
                    if (outLen == starts.length) {
                        starts = Arrays.copyOf(starts, starts.length * 2);
                        ends = Arrays.copyOf(ends, ends.length * 2);
                    }
                    out.append(canonical.charAt(i));
                    starts[outLen] = mStart;
                    ends[outLen] = mEnd;
                    outLen++;
                }
                cursor = mEnd;
            }
            if (out == null) {
                return null;
            }
            for (int i = cursor; i < text.length(); i++) {
                if (outLen == starts.length) {
                    starts = java.util.Arrays.copyOf(starts, starts.length * 2);
                    ends = java.util.Arrays.copyOf(ends, ends.length * 2);
                }
                out.append(text.charAt(i));
                starts[outLen] = i;
                ends[outLen] = i + 1;
                outLen++;
            }
            return new RewrittenText(out.toString(), starts, ends);
        }
    }

    private record CompiledPattern(Pattern pattern, RegexPrefilter prefilter) {
    }

    private record ScopedWordRule(
            String source,
            AhoCorasickMatcher matcher,
            List<Pattern> excludes,
            List<String> allows) {
    }

    private record CompiledRegexRule(
            String id,
            FlagSeverity severity,
            List<CompiledPattern> patterns,
            List<Pattern> excludes,
            List<String> allows) {
    }
}
