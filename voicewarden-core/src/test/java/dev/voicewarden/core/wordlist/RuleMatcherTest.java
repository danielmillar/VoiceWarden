package dev.voicewarden.core.wordlist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.voicewarden.api.FlagSeverity;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class RuleMatcherTest {

    private static final ParsedRules DEFAULT_RULES = RulesParser.parseDefault();
    private static final RuleMatcher DEFAULT_MATCHER = RuleMatcher.compile(
            WordlistParser.parseDefault(WordlistConfig.defaults()),
            WordlistConfig.defaults(),
            DEFAULT_RULES);

    @Test
    void bundledRulesParseCleanlyAndCompile() {
        assertTrue(DEFAULT_RULES.warnings().isEmpty(), DEFAULT_RULES.warnings().toString());
        assertFalse(DEFAULT_RULES.allowlist().isEmpty());
        assertTrue(DEFAULT_RULES.enabledRules().size() >= 15);
        assertTrue(DEFAULT_MATCHER.ruleCount() >= 15);
        assertTrue(DEFAULT_MATCHER.regexPatternCount() >= 15);
    }

    @Test
    void excludeRegexGuardsPreventMutingReportsOrCondemnations() {
        assertEquals(FlagSeverity.SEVERE,
                DEFAULT_MATCHER.match("send me nudes or I will leak your pictures").highestSeverity());
        assertEquals(FlagSeverity.MODERATE,
                DEFAULT_MATCHER.match("never send me nudes or they will leak it").highestSeverity());

        assertEquals(FlagSeverity.SEVERE,
                DEFAULT_MATCHER.match("trade underage nudes with me").highestSeverity());
        assertEquals(FlagSeverity.MILD,
                DEFAULT_MATCHER.match("report anyone who tries to share underage nudes").highestSeverity());
    }

    @Test
    void prefilterNeverSuppressesAMatchingDefaultRegex() {
        List<String> probes = List.of(
                "203.0.113.42", "bob@example.com", "steve at gmail dot com", "555-123-4567",
                "555-1234", "5551234567", "five five five zero one nine nine",
                "discord.gg/abc123", "play.rival.net", "rival dot net",
                "send me nudes or I will leak them", "share underage nudes",
                "kill all jews", "all muslims should die",
                "dirty immigrant", "worthless black player",
                "n.i.g.g.e.r", "f.a.g.g.o.t", "k.i.k.e");
        for (RuleDefinition rule : DEFAULT_RULES.enabledRules()) {
            for (String raw : rule.regex()) {
                Pattern pattern = Pattern.compile(raw, RulesParser.REGEX_FLAGS);
                RegexPrefilter prefilter = RegexPrefilter.analyze(raw);
                for (String probe : probes) {
                    if (pattern.matcher(probe).find()) {
                        String lower = probe.toLowerCase(Locale.ROOT);
                        boolean digit = probe.chars().anyMatch(c -> c >= '0' && c <= '9');
                        boolean dot = probe.indexOf('.') >= 0;
                        boolean at = probe.indexOf('@') >= 0;
                        assertTrue(prefilter.mightMatch(lower, digit, dot, at),
                                "Prefilter missed probe '" + probe + "' for regex: " + raw);
                    }
                }
            }
        }
    }

    @Test
    void regexBudgetAbortsPathologicalBacktrackingWithoutHanging() {
        ParsedRules pathological = RulesParser.parse("""
                rules:
                  slow:
                    enabled: true
                    severity: MILD
                    regex:
                      - '(a+)+$'
                """);
        RuleMatcher matcher = RuleMatcher.compile(ParsedWordlist.EMPTY, WordlistConfig.defaults(), pathological, Duration.ofMillis(10));
        long start = System.nanoTime();
        WordlistMatchResult result = matcher.match("a".repeat(35) + "!");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertFalse(result.hasMatches());
        assertTrue(elapsedMs < 500, "Pathological regex took too long: " + elapsedMs + " ms");
    }

    @Test
    void parserReportsInvalidRegexUnknownSeverityAndBrokenYaml() {
        ParsedRules broken = RulesParser.parse("rules: [unclosed");
        assertEquals(1, broken.warnings().size());

        ParsedRules badRules = RulesParser.parse("""
                rules:
                  bad-sev:
                    severity: EXTREME
                    words: [foo]
                  bad-regex:
                    severity: MILD
                    regex:
                      - '[unclosed'
                      - 'valid'
                """);
        assertEquals(2, badRules.warnings().size(), badRules.warnings().toString());
        assertEquals(1, badRules.rules().size());
        assertEquals(List.of("valid"), badRules.rules().getFirst().regex());
    }

    @Test
    void prefilterDoesNotDropQuantifiedLettersOrMultiCharEscapes() {
        ParsedRules rules = RulesParser.parse("""
                rules:
                  stretched:
                    enabled: true
                    severity: MILD
                    regex:
                      - 'f+u+c+k+'
                      - 'fo+bar'
                      - 'ca{2,4}b'
                      - '\\x41\\x42'
                """);
        RuleMatcher matcher = RuleMatcher.compile(ParsedWordlist.EMPTY, WordlistConfig.defaults(), rules);
        assertTrue(matcher.match("ffuucckk").hasMatches());
        assertTrue(matcher.match("foooobar").hasMatches());
        assertTrue(matcher.match("caaaab").hasMatches());
        assertTrue(matcher.match("AB").hasMatches());
    }

    @Test
    void perRuleAllowDoesNotSuppressOtherRulesOrGlobalWordlist() {
        ParsedWordlist wordlist = WordlistParser.parse("[EN-MUTE]\nfrell\n", WordlistConfig.defaults());
        ParsedRules rules = RulesParser.parse("""
                rules:
                  rule-a:
                    enabled: true
                    severity: MILD
                    words: [zorp]
                    allow: [safe zorp, safe frell]
                  rule-b:
                    enabled: true
                    severity: SEVERE
                    words: [zorp]
                """);
        RuleMatcher matcher = RuleMatcher.compile(wordlist, WordlistConfig.defaults(), rules);
        WordlistMatchResult zorpResult = matcher.match("safe zorp");
        assertTrue(zorpResult.hasMatches());
        assertEquals(FlagSeverity.SEVERE, zorpResult.highestSeverity());
        assertTrue(matcher.match("safe frell").hasMatches());
    }

    @Test
    void unicodeCaseExpansionDoesNotShiftRuleAllowOffsets() {
        ParsedRules rules = RulesParser.parse("""
                rules:
                  domains:
                    enabled: true
                    severity: MILD
                    regex:
                      - 'example\\.com'
                    allow:
                      - 'safe.example.com'
                """);
        RuleMatcher matcher = RuleMatcher.compile(ParsedWordlist.EMPTY, WordlistConfig.defaults(), rules);
        assertFalse(matcher.match("\u0130\u0130 visit safe.example.com today").hasMatches());
        assertTrue(matcher.match("\u0130\u0130 visit bad.example.com today").hasMatches());
    }

    @Test
    void excludeRegexSuppressesWordAndPhraseRulesWithoutHidingOtherRules() {
        ParsedWordlist wordlist = WordlistParser.parse("[EN-PROFANITY]\nzorp\n", WordlistConfig.defaults());
        ParsedRules rules = RulesParser.parse("""
                rules:
                  threats:
                    enabled: true
                    severity: SEVERE
                    words:
                      - zorp
                    phrases:
                      - steal your base
                      - i'll grief you
                    exclude_regex:
                      - '\\b(?:never|report)\\b'
                """);
        RuleMatcher matcher = RuleMatcher.compile(wordlist, WordlistConfig.defaults(), rules);

        assertTrue(matcher.flaggedPatternCount() >= 4);
        assertEquals(FlagSeverity.SEVERE, matcher.match("i will steal your base").highestSeverity());
        assertFalse(matcher.match("never steal your base").hasMatches());
        assertFalse(matcher.match("report anyone who tries to steal your base").hasMatches());

        assertEquals(FlagSeverity.SEVERE, matcher.match("i'll grief you today").highestSeverity());
        assertFalse(matcher.match("never i'll grief you today").hasMatches());

        assertEquals(FlagSeverity.SEVERE, matcher.match("you zorp").highestSeverity());
        WordlistMatchResult excludedSevereKeepsMild = matcher.match("never zorp");
        assertTrue(excludedSevereKeepsMild.hasMatches());
        assertEquals(FlagSeverity.MILD, excludedSevereKeepsMild.highestSeverity());
    }

    @Test
    void parserMarksBrokenYamlAndInvalidStructureAsParseFailed() {
        ParsedRules brokenYaml = RulesParser.parse("rules: [unclosed");
        assertTrue(brokenYaml.parseFailed());

        ParsedRules nonMapRoot = RulesParser.parse("- item");
        assertTrue(nonMapRoot.parseFailed());

        ParsedRules nonMapRules = RulesParser.parse("rules:\n  - not-a-map\n");
        assertTrue(nonMapRules.parseFailed());

        ParsedRules partialWarning = RulesParser.parse("""
                rules:
                  bad:
                    severity: MILD
                    regex:
                      - '[unclosed'
                """);
        assertFalse(partialWarning.parseFailed());
        assertFalse(RulesParser.parse("").parseFailed());
        assertFalse(RulesParser.parse("# comment only\n").parseFailed());
        assertFalse(RulesParser.parse("rules: {}\n").parseFailed());
        assertTrue(RulesParser.parse("rules:\n").parseFailed());
        assertTrue(RulesParser.parse("rules: null\n").parseFailed());
        assertTrue(RulesParser.parse("rules: ~\n").parseFailed());
        assertTrue(RulesParser.parse("~\n").parseFailed());
    }

    @Test
    void apostropheFoldingDoesNotBypassGlobalAllowlist() {
        ParsedRules rules = RulesParser.parse("""
                allowlist:
                  - "i'll grief you"
                rules:
                  scoped:
                    enabled: true
                    severity: SEVERE
                    phrases:
                      - "i'll grief you"
                    exclude_regex:
                      - '\\bnever\\b'
                  unscoped:
                    enabled: true
                    severity: MODERATE
                    phrases:
                      - "i'll grief you"
                """);
        RuleMatcher matcher = RuleMatcher.compile(ParsedWordlist.EMPTY, WordlistConfig.defaults(), rules);
        assertFalse(matcher.match("i'll grief you").hasMatches());
        assertFalse(matcher.match("ill grief you").hasMatches());
    }

    @Test
    void conservativeOptInSlangAliasesRespectWordBoundariesAllowlistAndExcludes() {
        assertTrue(RulesParser.parseDefault().aliases().isEmpty(), "bundled rules must ship with no active aliases by default");

        ParsedRules rules = RulesParser.parse("""
                allowlist:
                  - "ooh woo safe"
                aliases:
                  uwu:
                    - "ooh woo"
                    - "oo woo"
                rules:
                  slang:
                    enabled: true
                    severity: MILD
                    words:
                      - uwu
                    exclude_regex:
                      - '\\bquoting\\b'
                """);
        assertEquals(List.of(), rules.warnings());
        RuleMatcher matcher = RuleMatcher.compile(ParsedWordlist.EMPTY, WordlistConfig.defaults(), rules);
        assertEquals(2, matcher.aliasCount());

        WordlistMatchResult hit = matcher.match("he said ooh woo again");
        assertTrue(hit.hasMatches());
        assertEquals("uwu", hit.matches().getFirst().word());
        assertEquals("ooh woo", "he said ooh woo again".substring(
                hit.matches().getFirst().startIndex(), hit.matches().getFirst().endIndex()));

        assertFalse(matcher.match("fooh wood").hasMatches(), "aliases must require whole-word boundaries");
        assertFalse(matcher.match("quoting ooh woo in chat").hasMatches(), "aliases must respect exclude_regex");
    }
}
