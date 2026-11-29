package dev.voicewarden.core.moderation;

import java.util.List;

public record CustomCommandPlan(
        List<String> commands,
        List<String> firedKeywords,
        boolean muteCommandsRan,
        boolean profanityCommandsRan) {

    private static final CustomCommandPlan EMPTY = new CustomCommandPlan(List.of(), List.of(), false, false);

    public CustomCommandPlan {
        commands = List.copyOf(commands);
        firedKeywords = List.copyOf(firedKeywords);
    }

    public static CustomCommandPlan empty() {
        return EMPTY;
    }

    public boolean keywordCommandsRan() {
        return !firedKeywords.isEmpty();
    }

    public boolean isEmpty() {
        return commands.isEmpty() && firedKeywords.isEmpty();
    }

    public CustomCommandPlan withExtraCommand(String command) {
        List<String> combined = new java.util.ArrayList<>(commands.size() + 1);
        combined.addAll(commands);
        combined.add(command);
        return new CustomCommandPlan(combined, firedKeywords, muteCommandsRan, profanityCommandsRan);
    }
}
