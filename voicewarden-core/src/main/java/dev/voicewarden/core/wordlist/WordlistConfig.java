package dev.voicewarden.core.wordlist;

import java.util.List;
import java.util.Locale;

public record WordlistConfig(
        List<String> enabledLanguages,
        boolean partialMatch,
        boolean caseSensitive,
        List<String> extraProfanityWords,
        List<String> extraModerateWords,
        List<String> extraMuteWords,
        List<String> extraAllowWords) {

    public static final String ALL_LANGUAGES = "*";

    public WordlistConfig {
        enabledLanguages = enabledLanguages == null ? List.of() : enabledLanguages.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        extraProfanityWords = copy(extraProfanityWords);
        extraModerateWords = copy(extraModerateWords);
        extraMuteWords = copy(extraMuteWords);
        extraAllowWords = copy(extraAllowWords);
    }

    public static WordlistConfig defaults() {
        return new WordlistConfig(List.of(), false, false, List.of(), List.of(), List.of(), List.of());
    }

    public boolean allLanguagesEnabled() {
        return enabledLanguages.isEmpty() || enabledLanguages.contains(ALL_LANGUAGES);
    }

    public boolean isLanguageEnabled(String language) {
        return allLanguagesEnabled() || enabledLanguages.contains(language.trim().toLowerCase(Locale.ROOT));
    }

    public List<String> extraWords(WordlistTier tier) {
        return switch (tier) {
            case PROFANITY -> extraProfanityWords;
            case MODERATE -> extraModerateWords;
            case MUTE -> extraMuteWords;
            case ALLOW -> extraAllowWords;
        };
    }

    private static List<String> copy(List<String> words) {
        return words == null ? List.of() : words.stream().filter(s -> s != null && !s.isBlank()).toList();
    }
}
