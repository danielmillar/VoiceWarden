package dev.voicewarden.core.discord;

public enum IncludeTranscriptMode {
    FLAGGED,
    MUTED,
    BOTH,
    NONE;

    public boolean includesFlagged() {
        return this == FLAGGED || this == BOTH;
    }

    public boolean includesMuted() {
        return this == MUTED || this == BOTH;
    }
}
