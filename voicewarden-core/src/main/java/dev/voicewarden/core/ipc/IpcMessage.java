package dev.voicewarden.core.ipc;

import dev.voicewarden.api.ConfirmationState;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public sealed interface IpcMessage {

    default IpcMessageType type() {
        return switch (this) {
            case AuthRequest ignored -> IpcMessageType.AUTH_REQ;
            case AuthOk ignored -> IpcMessageType.AUTH_OK;
            case AuthFail ignored -> IpcMessageType.AUTH_FAIL;
            case Ping ignored -> IpcMessageType.PING;
            case Pong ignored -> IpcMessageType.PONG;
            case AudioLiveChunk ignored -> IpcMessageType.AUDIO_LIVE_CHUNK;
            case AudioFinal ignored -> IpcMessageType.AUDIO_FINAL;
            case VerifyRequest ignored -> IpcMessageType.VERIFY_REQUEST;
            case DropUtterance ignored -> IpcMessageType.DROP_UTTERANCE;
            case AudioTagRequest ignored -> IpcMessageType.AUDIO_TAG_REQUEST;
            case AudioTagResult ignored -> IpcMessageType.AUDIO_TAG_RESULT;
            case TranscriptResult ignored -> IpcMessageType.TRANSCRIPT_RESULT;
            case EngineStatusRequest ignored -> IpcMessageType.ENGINE_STATUS_REQ;
            case EngineStatusResponse ignored -> IpcMessageType.ENGINE_STATUS_RESP;
            case Shutdown ignored -> IpcMessageType.SHUTDOWN;
        };
    }

    record AuthRequest(IpcAuthToken token) implements IpcMessage {
        public AuthRequest {
            Objects.requireNonNull(token, "token");
        }
    }

    record AuthOk(String engineVersion, String profile) implements IpcMessage {
        public AuthOk {
            Objects.requireNonNull(engineVersion, "engineVersion");
            Objects.requireNonNull(profile, "profile");
        }
    }

    record AuthFail(String reason) implements IpcMessage {
        public AuthFail {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record Ping(long nonce) implements IpcMessage {
    }

    record Pong(long nonce) implements IpcMessage {
    }

    record AudioLiveChunk(UUID playerId, long utteranceId, int chunkIndex, boolean endOfUtterance, short[] pcm16)
            implements IpcMessage {
        public AudioLiveChunk {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(pcm16, "pcm16");
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof AudioLiveChunk other && playerId.equals(other.playerId)
                    && utteranceId == other.utteranceId && chunkIndex == other.chunkIndex
                    && endOfUtterance == other.endOfUtterance && Arrays.equals(pcm16, other.pcm16);
        }

        @Override
        public int hashCode() {
            return Objects.hash(playerId, utteranceId, chunkIndex, endOfUtterance, Arrays.hashCode(pcm16));
        }

        @Override
        public String toString() {
            return "AudioLiveChunk[playerId=" + playerId + ", utteranceId=" + utteranceId + ", chunkIndex=" + chunkIndex
                    + ", endOfUtterance=" + endOfUtterance + ", samples=" + pcm16.length + "]";
        }
    }

    record AudioFinal(UUID playerId, long utteranceId, boolean requestDoubleCheck, short[] pcm16) implements IpcMessage {
        public AudioFinal {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(pcm16, "pcm16");
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof AudioFinal other && playerId.equals(other.playerId)
                    && utteranceId == other.utteranceId && requestDoubleCheck == other.requestDoubleCheck
                    && Arrays.equals(pcm16, other.pcm16);
        }

        @Override
        public int hashCode() {
            return Objects.hash(playerId, utteranceId, requestDoubleCheck, Arrays.hashCode(pcm16));
        }

        @Override
        public String toString() {
            return "AudioFinal[playerId=" + playerId + ", utteranceId=" + utteranceId + ", requestDoubleCheck="
                    + requestDoubleCheck + ", samples=" + pcm16.length + "]";
        }
    }

    record VerifyRequest(UUID playerId, long utteranceId, String primaryTranscript, short[] pcm16) implements IpcMessage {
        public VerifyRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(primaryTranscript, "primaryTranscript");
            Objects.requireNonNull(pcm16, "pcm16");
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof VerifyRequest other && playerId.equals(other.playerId)
                    && utteranceId == other.utteranceId && primaryTranscript.equals(other.primaryTranscript)
                    && Arrays.equals(pcm16, other.pcm16);
        }

        @Override
        public int hashCode() {
            return Objects.hash(playerId, utteranceId, primaryTranscript, Arrays.hashCode(pcm16));
        }

        @Override
        public String toString() {
            return "VerifyRequest[playerId=" + playerId + ", utteranceId=" + utteranceId + ", primaryTranscript="
                    + primaryTranscript + ", samples=" + pcm16.length + "]";
        }
    }

    record DropUtterance(UUID playerId, long utteranceId) implements IpcMessage {
        public DropUtterance {
            Objects.requireNonNull(playerId, "playerId");
        }
    }

    record AudioTag(String name, float score) {
        public AudioTag {
            Objects.requireNonNull(name, "name");
        }
    }

    record AudioTagRequest(UUID playerId, long utteranceId, int durationMs, short[] pcm16) implements IpcMessage {
        public AudioTagRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(pcm16, "pcm16");
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof AudioTagRequest other && playerId.equals(other.playerId)
                    && utteranceId == other.utteranceId && durationMs == other.durationMs
                    && Arrays.equals(pcm16, other.pcm16);
        }

        @Override
        public int hashCode() {
            return Objects.hash(playerId, utteranceId, durationMs, Arrays.hashCode(pcm16));
        }

        @Override
        public String toString() {
            return "AudioTagRequest[playerId=" + playerId + ", utteranceId=" + utteranceId
                    + ", durationMs=" + durationMs + ", samples=" + pcm16.length + "]";
        }
    }

    record AudioTagResult(
            UUID playerId,
            long utteranceId,
            int durationMs,
            float musicScore,
            float speechScore,
            List<AudioTag> topTags,
            int latencyMs) implements IpcMessage {
        public AudioTagResult {
            Objects.requireNonNull(playerId, "playerId");
            topTags = topTags == null ? List.of() : List.copyOf(topTags);
        }
    }

    record TranscriptResult(
            UUID playerId,
            long utteranceId,
            boolean isFinal,
            boolean isLive,
            boolean isVerificationResult,
            ConfirmationState confirmationState,
            String text,
            String language,
            int latencyMs) implements IpcMessage {
        public TranscriptResult {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(confirmationState, "confirmationState");
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(language, "language");
        }
    }

    record EngineStatusRequest() implements IpcMessage {
    }

    record EngineStatusResponse(
            long uptimeMs,
            long processedLive,
            long processedFinal,
            long processedVerify,
            long droppedOverload,
            int queuedJobs,
            String profile,
            boolean ready) implements IpcMessage {
        public EngineStatusResponse {
            Objects.requireNonNull(profile, "profile");
        }
    }

    record Shutdown() implements IpcMessage {
    }
}
