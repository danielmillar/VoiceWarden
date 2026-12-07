package dev.voicewarden.core.wordlist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DefaultWordlistTest {

    private static final ParsedWordlist DEFAULT = WordlistParser.parseDefault(WordlistConfig.defaults());

    @Test
    void parsesCleanlyAndCoversEveryEnglishTier() {
        assertTrue(DEFAULT.warnings().isEmpty(), DEFAULT.warnings().toString());
        assertEquals(Set.of("en"), DEFAULT.languages());
        for (WordlistTier tier : WordlistTier.values()) {
            assertFalse(DEFAULT.entries("en", tier).isEmpty(), "en " + tier);
        }
    }

    @Test
    void everyAllowEntryProtectsAFlaggedTerm() {
        List<String> flagged = DEFAULT.entries().stream()
                .filter(entry -> !entry.tier().isAllow())
                .map(entry -> TextNormalizer.normalizeTerm(entry.term(), false))
                .toList();
        for (WordlistEntry allow : DEFAULT.entries(WordlistTier.ALLOW)) {
            String term = TextNormalizer.normalizeTerm(allow.term(), false);
            assertTrue(flagged.stream().anyMatch(term::contains),
                    "[" + allow.language() + "-ALLOW] " + allow.term() + " does not contain any flagged term");
        }
    }

    @Test
    void noFlaggedTermAppearsInMultipleTiers() {
        Set<String> seen = new HashSet<>();
        for (WordlistEntry entry : DEFAULT.entries()) {
            if (entry.tier().isAllow()) {
                continue;
            }
            String norm = TextNormalizer.normalizeTerm(entry.term(), false);
            assertTrue(seen.add(norm), "Duplicate flagged term across tiers: " + entry.term());
        }
    }
}
