package dev.voicewarden.engine;

import dev.voicewarden.core.ipc.IpcMessage;
import java.util.Objects;
import java.util.UUID;

public sealed interface TranscriptionJob {

    UUID playerId();

    long utteranceId();

    long enqueuedNanos();

    default Lane lane() {
        return this instanceof Final || this instanceof Tag ? Lane.FINAL : Lane.PRIORITY;
    }

    static TranscriptionJob from(IpcMessage message) {
        long now = System.nanoTime();
        return switch (message) {
            case IpcMessage.AudioLiveChunk c -> new Live(c.playerId(), c.utteranceId(), c.chunkIndex(), c.endOfUtterance(), c.pcm16(), now);
            case IpcMessage.AudioFinal a -> new Final(a.playerId(), a.utteranceId(), a.requestDoubleCheck(), a.pcm16(), now);
            case IpcMessage.VerifyRequest v -> new Verify(v.playerId(), v.utteranceId(), v.primaryTranscript(), v.pcm16(), now);
            case IpcMessage.AudioTagRequest t -> new Tag(t.playerId(), t.utteranceId(), t.durationMs(), t.pcm16(), now);
            default -> null;
        };
    }

    enum Lane {
        PRIORITY,
        FINAL
    }

    record Live(UUID playerId, long utteranceId, int chunkIndex, boolean endOfUtterance, short[] pcm16k,
            long enqueuedNanos) implements TranscriptionJob {
        public Live {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(pcm16k, "pcm16k");
        }
    }

    record Final(UUID playerId, long utteranceId, boolean requestDoubleCheck, short[] pcm16k, long enqueuedNanos)
            implements TranscriptionJob {
        public Final {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(pcm16k, "pcm16k");
        }
    }

    record Verify(UUID playerId, long utteranceId, String primaryTranscript, short[] pcm16k, long enqueuedNanos)
            implements TranscriptionJob {
        public Verify {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(primaryTranscript, "primaryTranscript");
            Objects.requireNonNull(pcm16k, "pcm16k");
        }
    }

    record Tag(UUID playerId, long utteranceId, int durationMs, short[] pcm16k, long enqueuedNanos)
            implements TranscriptionJob {
        public Tag {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(pcm16k, "pcm16k");
        }
    }
}
