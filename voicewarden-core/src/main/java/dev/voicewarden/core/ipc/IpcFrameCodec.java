package dev.voicewarden.core.ipc;

import dev.voicewarden.api.ConfirmationState;
import dev.voicewarden.core.ipc.IpcMessage.AudioFinal;
import dev.voicewarden.core.ipc.IpcMessage.AudioLiveChunk;
import dev.voicewarden.core.ipc.IpcMessage.AudioTag;
import dev.voicewarden.core.ipc.IpcMessage.AudioTagRequest;
import dev.voicewarden.core.ipc.IpcMessage.AudioTagResult;
import dev.voicewarden.core.ipc.IpcMessage.AuthFail;
import dev.voicewarden.core.ipc.IpcMessage.AuthOk;
import dev.voicewarden.core.ipc.IpcMessage.AuthRequest;
import dev.voicewarden.core.ipc.IpcMessage.DropUtterance;
import dev.voicewarden.core.ipc.IpcMessage.EngineStatusRequest;
import dev.voicewarden.core.ipc.IpcMessage.EngineStatusResponse;
import dev.voicewarden.core.ipc.IpcMessage.Ping;
import dev.voicewarden.core.ipc.IpcMessage.Pong;
import dev.voicewarden.core.ipc.IpcMessage.Shutdown;
import dev.voicewarden.core.ipc.IpcMessage.TranscriptResult;
import dev.voicewarden.core.ipc.IpcMessage.VerifyRequest;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class IpcFrameCodec {

    public static final int HEADER_BYTES = 5;
    public static final int MAX_PAYLOAD_BYTES = 8 * 1024 * 1024;
    public static final int MAX_SAMPLES_PER_FRAME = (MAX_PAYLOAD_BYTES - 64) / 2;

    public static final int FLAG_END_OF_UTTERANCE = 0x01;
    public static final int FLAG_REQUEST_DOUBLE_CHECK = 0x01;
    public static final int FLAG_IS_FINAL = 0x01;
    public static final int FLAG_IS_LIVE = 0x02;
    public static final int FLAG_IS_VERIFICATION_RESULT = 0x04;

    public static final byte CONFIRMATION_UNCHECKED = 0;
    public static final byte CONFIRMATION_CONFIRMED = 1;
    public static final byte CONFIRMATION_UNCONFIRMED = 2;

    private IpcFrameCodec() {
    }

    public static ByteBuffer encode(IpcMessage message) throws IpcProtocolException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream(256);
        DataOutputStream out = new DataOutputStream(raw);
        try {
            out.writeInt(0);
            out.writeByte(message.type().id());
            writePayload(out, raw, message);
        } catch (IpcProtocolException e) {
            throw e;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        byte[] bytes = raw.toByteArray();
        int payloadSize = bytes.length - HEADER_BYTES;
        if (payloadSize > MAX_PAYLOAD_BYTES) {
            throw frameTooLarge(message.type(), payloadSize);
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(0, payloadSize);
        return buf;
    }

    public static void writeFrame(WritableByteChannel channel, IpcMessage message) throws IOException {
        ByteBuffer frame = encode(message);
        while (frame.hasRemaining()) {
            channel.write(frame);
        }
    }

    public static IpcMessage readFrame(ReadableByteChannel channel) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN);
        readFully(channel, header, true);
        int length = header.getInt(0);
        if (length < 0 || length > MAX_PAYLOAD_BYTES) {
            throw new IpcProtocolException("Frame payload length " + Integer.toUnsignedString(length)
                    + " is outside 0.." + MAX_PAYLOAD_BYTES);
        }
        IpcMessageType type = IpcMessageType.fromId(header.get(4));
        ByteBuffer payload = ByteBuffer.allocate(length).order(ByteOrder.BIG_ENDIAN);
        readFully(channel, payload, false);
        return decode(type, payload.flip());
    }

    public static IpcMessage decode(IpcMessageType type, ByteBuffer payload) throws IpcProtocolException {
        ByteBuffer buf = payload.order(ByteOrder.BIG_ENDIAN);
        try {
            IpcMessage message = decodePayload(type, buf);
            if (buf.hasRemaining()) {
                throw new IpcProtocolException(type + " frame has " + buf.remaining() + " unexpected trailing bytes");
            }
            return message;
        } catch (BufferUnderflowException e) {
            throw new IpcProtocolException(type + " frame payload is truncated", e);
        }
    }

    public static byte encodeConfirmation(ConfirmationState state) {
        return switch (state) {
            case UNCHECKED -> CONFIRMATION_UNCHECKED;
            case CONFIRMED -> CONFIRMATION_CONFIRMED;
            case UNCONFIRMED -> CONFIRMATION_UNCONFIRMED;
        };
    }

    public static ConfirmationState decodeConfirmation(byte value) throws IpcProtocolException {
        return switch (value) {
            case CONFIRMATION_UNCHECKED -> ConfirmationState.UNCHECKED;
            case CONFIRMATION_CONFIRMED -> ConfirmationState.CONFIRMED;
            case CONFIRMATION_UNCONFIRMED -> ConfirmationState.UNCONFIRMED;
            default -> throw new IpcProtocolException("Unknown confirmation state " + (value & 0xFF));
        };
    }

    private static void writePayload(DataOutputStream out, ByteArrayOutputStream raw, IpcMessage message) throws IOException {
        switch (message) {
            case AuthRequest m -> out.write(m.token().bytes());
            case AuthOk m -> {
                putString(out, raw, message.type(), m.engineVersion());
                putString(out, raw, message.type(), m.profile());
            }
            case AuthFail m -> putString(out, raw, message.type(), m.reason());
            case Ping m -> out.writeLong(m.nonce());
            case Pong m -> out.writeLong(m.nonce());
            case AudioLiveChunk m -> {
                putUuid(out, m.playerId());
                out.writeLong(m.utteranceId());
                out.writeInt(m.chunkIndex());
                out.writeByte(m.endOfUtterance() ? FLAG_END_OF_UTTERANCE : 0);
                putPcm(out, raw, message.type(), m.pcm16());
            }
            case AudioFinal m -> {
                putUuid(out, m.playerId());
                out.writeLong(m.utteranceId());
                out.writeByte(m.requestDoubleCheck() ? FLAG_REQUEST_DOUBLE_CHECK : 0);
                putPcm(out, raw, message.type(), m.pcm16());
            }
            case VerifyRequest m -> {
                putUuid(out, m.playerId());
                out.writeLong(m.utteranceId());
                putString(out, raw, message.type(), m.primaryTranscript());
                putPcm(out, raw, message.type(), m.pcm16());
            }
            case DropUtterance m -> {
                putUuid(out, m.playerId());
                out.writeLong(m.utteranceId());
            }
            case AudioTagRequest m -> {
                putUuid(out, m.playerId());
                out.writeLong(m.utteranceId());
                out.writeInt(m.durationMs());
                putPcm(out, raw, message.type(), m.pcm16());
            }
            case TranscriptResult m -> {
                putUuid(out, m.playerId());
                out.writeLong(m.utteranceId());
                int flags = (m.isFinal() ? FLAG_IS_FINAL : 0)
                        | (m.isLive() ? FLAG_IS_LIVE : 0)
                        | (m.isVerificationResult() ? FLAG_IS_VERIFICATION_RESULT : 0);
                out.writeByte(flags);
                out.writeByte(encodeConfirmation(m.confirmationState()));
                putString(out, raw, message.type(), m.text());
                putString(out, raw, message.type(), m.language());
                out.writeInt(m.latencyMs());
            }
            case AudioTagResult m -> {
                putUuid(out, m.playerId());
                out.writeLong(m.utteranceId());
                out.writeInt(m.durationMs());
                out.writeFloat(m.musicScore());
                out.writeFloat(m.speechScore());
                out.writeInt(m.topTags().size());
                for (AudioTag tag : m.topTags()) {
                    putString(out, raw, message.type(), tag.name());
                    out.writeFloat(tag.score());
                }
                out.writeInt(m.latencyMs());
            }
            case EngineStatusRequest ignored -> {
            }
            case EngineStatusResponse m -> {
                out.writeLong(m.uptimeMs());
                out.writeLong(m.processedLive());
                out.writeLong(m.processedFinal());
                out.writeLong(m.processedVerify());
                out.writeLong(m.droppedOverload());
                out.writeInt(m.queuedJobs());
                putString(out, raw, message.type(), m.profile());
                out.writeByte(m.ready() ? 1 : 0);
            }
            case Shutdown ignored -> {
            }
        }
    }

    private static IpcMessage decodePayload(IpcMessageType type, ByteBuffer buf) throws IpcProtocolException {
        return switch (type) {
            case AUTH_REQ -> {
                if (buf.remaining() != IpcAuthToken.LENGTH_BYTES) {
                    throw new IpcProtocolException("AUTH_REQ token must be " + IpcAuthToken.LENGTH_BYTES
                            + " bytes, got " + buf.remaining());
                }
                byte[] token = new byte[IpcAuthToken.LENGTH_BYTES];
                buf.get(token);
                yield new AuthRequest(IpcAuthToken.of(token));
            }
            case AUTH_OK -> new AuthOk(getString(buf), getString(buf));
            case AUTH_FAIL -> new AuthFail(getString(buf));
            case PING -> new Ping(buf.getLong());
            case PONG -> new Pong(buf.getLong());
            case AUDIO_LIVE_CHUNK -> {
                UUID playerId = getUuid(buf);
                long utteranceId = buf.getLong();
                int chunkIndex = buf.getInt();
                int flags = getFlags(buf, FLAG_END_OF_UTTERANCE, type);
                yield new AudioLiveChunk(playerId, utteranceId, chunkIndex, (flags & FLAG_END_OF_UTTERANCE) != 0, getPcm(buf));
            }
            case AUDIO_FINAL -> {
                UUID playerId = getUuid(buf);
                long utteranceId = buf.getLong();
                int flags = getFlags(buf, FLAG_REQUEST_DOUBLE_CHECK, type);
                yield new AudioFinal(playerId, utteranceId, (flags & FLAG_REQUEST_DOUBLE_CHECK) != 0, getPcm(buf));
            }
            case VERIFY_REQUEST -> new VerifyRequest(getUuid(buf), buf.getLong(), getString(buf), getPcm(buf));
            case DROP_UTTERANCE -> new DropUtterance(getUuid(buf), buf.getLong());
            case AUDIO_TAG_REQUEST -> new AudioTagRequest(getUuid(buf), buf.getLong(), buf.getInt(), getPcm(buf));
            case TRANSCRIPT_RESULT -> {
                UUID playerId = getUuid(buf);
                long utteranceId = buf.getLong();
                int flags = getFlags(buf, FLAG_IS_FINAL | FLAG_IS_LIVE | FLAG_IS_VERIFICATION_RESULT, type);
                ConfirmationState state = decodeConfirmation(buf.get());
                yield new TranscriptResult(
                        playerId, utteranceId,
                        (flags & FLAG_IS_FINAL) != 0,
                        (flags & FLAG_IS_LIVE) != 0,
                        (flags & FLAG_IS_VERIFICATION_RESULT) != 0,
                        state, getString(buf), getString(buf), buf.getInt());
            }
            case AUDIO_TAG_RESULT -> {
                UUID playerId = getUuid(buf);
                long utteranceId = buf.getLong();
                int durationMs = buf.getInt();
                float musicScore = buf.getFloat();
                float speechScore = buf.getFloat();
                int tagCount = buf.getInt();
                if (tagCount < 0 || tagCount > 64) {
                    throw new IpcProtocolException("Audio tag count " + tagCount + " is outside 0..64");
                }
                List<AudioTag> tags = new ArrayList<>(tagCount);
                for (int i = 0; i < tagCount; i++) {
                    tags.add(new AudioTag(getString(buf), buf.getFloat()));
                }
                yield new AudioTagResult(playerId, utteranceId, durationMs, musicScore, speechScore, tags, buf.getInt());
            }
            case ENGINE_STATUS_REQ -> new EngineStatusRequest();
            case ENGINE_STATUS_RESP -> new EngineStatusResponse(
                    buf.getLong(), buf.getLong(), buf.getLong(), buf.getLong(), buf.getLong(),
                    buf.getInt(), getString(buf), getBoolean(buf));
            case SHUTDOWN -> new Shutdown();
        };
    }

    private static void putString(DataOutputStream out, ByteArrayOutputStream raw, IpcMessageType type, String value)
            throws IOException {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        checkSize(raw, type, 4L + utf8.length);
        out.writeInt(utf8.length);
        out.write(utf8);
    }

    private static String getString(ByteBuffer buf) throws IpcProtocolException {
        int length = buf.getInt();
        if (length < 0 || length > buf.remaining()) {
            throw new IpcProtocolException("String length " + length + " exceeds the " + buf.remaining()
                    + " bytes left in the frame");
        }
        ByteBuffer slice = buf.slice(buf.position(), length);
        buf.position(buf.position() + length);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(slice)
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IpcProtocolException("String is not valid UTF-8", e);
        }
    }

    private static void putUuid(DataOutputStream out, UUID uuid) throws IOException {
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
    }

    private static UUID getUuid(ByteBuffer buf) {
        return new UUID(buf.getLong(), buf.getLong());
    }

    private static int getFlags(ByteBuffer buf, int allowed, IpcMessageType type) throws IpcProtocolException {
        int flags = buf.get() & 0xFF;
        if ((flags & ~allowed) != 0) {
            throw new IpcProtocolException(type + " has undefined flag bits 0x" + Integer.toHexString(flags & ~allowed));
        }
        return flags;
    }

    private static boolean getBoolean(ByteBuffer buf) throws IpcProtocolException {
        byte value = buf.get();
        if (value != 0 && value != 1) {
            throw new IpcProtocolException("Boolean byte must be 0 or 1, got " + (value & 0xFF));
        }
        return value == 1;
    }

    private static void putPcm(DataOutputStream out, ByteArrayOutputStream raw, IpcMessageType type, short[] pcm)
            throws IOException {
        long pcmBytes = 2L * pcm.length;
        checkSize(raw, type, 4L + pcmBytes);
        out.writeInt(pcm.length);
        byte[] bytes = new byte[(int) pcmBytes];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm);
        out.write(bytes);
    }

    private static short[] getPcm(ByteBuffer buf) throws IpcProtocolException {
        int sampleCount = buf.getInt();
        long byteCount = 2L * sampleCount;
        if (sampleCount < 0 || byteCount != buf.remaining()) {
            throw new IpcProtocolException("PCM sample count " + sampleCount + " does not match the "
                    + buf.remaining() + " PCM bytes in the frame");
        }
        short[] pcm = new short[sampleCount];
        int start = buf.position();
        buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
        buf.order(ByteOrder.BIG_ENDIAN).position(start + (int) byteCount);
        return pcm;
    }

    private static void checkSize(ByteArrayOutputStream raw, IpcMessageType type, long additional) throws IpcProtocolException {
        long projected = (long) raw.size() - HEADER_BYTES + additional;
        if (projected > MAX_PAYLOAD_BYTES) {
            throw frameTooLarge(type, projected);
        }
    }

    private static IpcProtocolException frameTooLarge(IpcMessageType type, long payloadSize) {
        return new IpcProtocolException(type + " payload of " + payloadSize
                + " bytes exceeds the " + MAX_PAYLOAD_BYTES + " byte frame limit");
    }

    private static void readFully(ReadableByteChannel channel, ByteBuffer buf, boolean frameStart) throws IOException {
        while (buf.hasRemaining()) {
            int n = channel.read(buf);
            if (n < 0) {
                if (frameStart && buf.position() == 0) {
                    throw new EOFException("IPC peer closed the connection");
                }
                throw new IpcProtocolException("IPC stream ended mid-frame after "
                        + buf.position() + " of " + buf.capacity() + " bytes");
            }
        }
    }
}
