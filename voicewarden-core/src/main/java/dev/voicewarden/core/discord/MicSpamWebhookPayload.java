package dev.voicewarden.core.discord;

import dev.voicewarden.api.VoiceAction;
import dev.voicewarden.core.audio.AcousticAbuseEvent;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record MicSpamWebhookPayload(
        UUID playerId,
        String playerName,
        AcousticAbuseEvent.Kind kind,
        double peakRms,
        double clippingRatio,
        int durationMs,
        VoiceAction actionTaken,
        short[] pcm16kAudio,
        Instant timestamp,
        int hitCount,
        double score,
        String detail) {

    public MicSpamWebhookPayload {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(playerName, "playerName");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(actionTaken, "actionTaken");
        Objects.requireNonNull(timestamp, "timestamp");
        hitCount = Math.max(1, hitCount);
        detail = detail == null ? "" : detail;
    }

    public MicSpamWebhookPayload(
            UUID playerId,
            String playerName,
            AcousticAbuseEvent.Kind kind,
            double peakRms,
            double clippingRatio,
            int durationMs,
            VoiceAction actionTaken,
            short[] pcm16kAudio,
            Instant timestamp) {
        this(playerId, playerName, kind, peakRms, clippingRatio, durationMs, actionTaken, pcm16kAudio, timestamp, 1, 0.0, "");
    }

    public static MicSpamWebhookPayload of(AcousticAbuseEvent event, String playerName, VoiceAction action, Instant timestamp) {
        return new MicSpamWebhookPayload(
                event.playerId(),
                playerName,
                event.kind(),
                event.peakRms(),
                event.clippingRatio(),
                event.durationMs(),
                action,
                event.pcm16k(),
                timestamp,
                event.hitCount(),
                event.score(),
                event.detail());
    }
}
