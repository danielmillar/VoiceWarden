package dev.voicewarden.core.wordlist;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ParsedRules(
        List<String> allowlist,
        List<RuleDefinition> rules,
        List<String> warnings,
        boolean parseFailed,
        Map<String, List<String>> aliases) {

    public static final ParsedRules EMPTY = new ParsedRules(List.of(), List.of(), List.of(), false, Map.of());

    public ParsedRules(List<String> allowlist, List<RuleDefinition> rules, List<String> warnings) {
        this(allowlist, rules, warnings, false, Map.of());
    }

    public ParsedRules(List<String> allowlist, List<RuleDefinition> rules, List<String> warnings, boolean parseFailed) {
        this(allowlist, rules, warnings, parseFailed, Map.of());
    }

    public ParsedRules {
        allowlist = List.copyOf(Objects.requireNonNull(allowlist, "allowlist"));
        rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
        Map<String, List<String>> normalized = new LinkedHashMap<>();
        if (aliases != null) {
            for (Map.Entry<String, List<String>> entry : aliases.entrySet()) {
                normalized.put(Objects.requireNonNull(entry.getKey(), "alias target"),
                        List.copyOf(Objects.requireNonNull(entry.getValue(), "alias variants")));
            }
        }
        aliases = Map.copyOf(normalized);
    }

    public static ParsedRules failed(String warning) {
        return new ParsedRules(List.of(), List.of(), List.of(Objects.requireNonNull(warning, "warning")), true, Map.of());
    }

    public List<RuleDefinition> enabledRules() {
        return rules.stream().filter(RuleDefinition::enabled).toList();
    }
}
