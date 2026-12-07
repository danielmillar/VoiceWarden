package dev.voicewarden.core.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class WavEncoder {

    public static final int HEADER_BYTES = 44;

    private static final int PCM_FORMAT = 1;
    private static final int BITS_PER_SAMPLE = 16;
    private static final int BYTES_PER_SAMPLE = 2;
    private static final int FMT_CHUNK_BYTES = 16;

    private WavEncoder() {
    }

    public static byte[] encodePcm16Mono(short[] samples, int sampleRate) {
        return encodePcm16Mono(samples, 0, samples.length, sampleRate);
    }

    public static byte[] encodePcm16Mono(short[] samples, int offset, int length, int sampleRate) {
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be positive, got " + sampleRate);
        }
        if (offset < 0 || length < 0 || offset + length > samples.length) {
            throw new IllegalArgumentException("Range " + offset + "+" + length + " is outside " + samples.length + " samples");
        }
        int dataBytes = length * BYTES_PER_SAMPLE;
        byte[] out = new byte[HEADER_BYTES + dataBytes];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) 'R').put((byte) 'I').put((byte) 'F').put((byte) 'F')
                .putInt(36 + dataBytes)
                .put((byte) 'W').put((byte) 'A').put((byte) 'V').put((byte) 'E')
                .put((byte) 'f').put((byte) 'm').put((byte) 't').put((byte) ' ')
                .putInt(FMT_CHUNK_BYTES)
                .putShort((short) PCM_FORMAT)
                .putShort((short) 1)
                .putInt(sampleRate)
                .putInt(sampleRate * BYTES_PER_SAMPLE)
                .putShort((short) BYTES_PER_SAMPLE)
                .putShort((short) BITS_PER_SAMPLE)
                .put((byte) 'd').put((byte) 'a').put((byte) 't').put((byte) 'a')
                .putInt(dataBytes);
        buf.asShortBuffer().put(samples, offset, length);
        return out;
    }
}
