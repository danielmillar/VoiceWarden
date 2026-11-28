package dev.voicewarden.core.audio;

import java.util.Objects;
import java.util.UUID;

public record AudioTagSlice(UUID playerId, long utteranceId, int durationMs, short[] pcm16k) {

    public AudioTagSlice {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(pcm16k, "pcm16k");
    }
}
