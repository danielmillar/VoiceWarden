package dev.voicewarden.core.wordlist;

import java.util.List;
import java.util.Objects;

public record ParsedRules(
        List<String> allowlist,
        List<RuleDefinition> rules,
        List<String> warnings,
        boolean parseFailed) {

    public static final ParsedRules EMPTY = new ParsedRules(List.of(), List.of(), List.of(), false);

    public ParsedRules(List<String> allowlist, List<RuleDefinition> rules, List<String> warnings) {
        this(allowlist, rules, warnings, false);
    }

    public ParsedRules {
        allowlist = List.copyOf(Objects.requireNonNull(allowlist, "allowlist"));
        rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
    }

    public static ParsedRules failed(String warning) {
        return new ParsedRules(List.of(), List.of(), List.of(Objects.requireNonNull(warning, "warning")), true);
    }

    public List<RuleDefinition> enabledRules() {
        return rules.stream().filter(RuleDefinition::enabled).toList();
    }
}
