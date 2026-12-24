package io.github.solarbiscuit.aegis.deflate;

import java.nio.ByteBuffer;
import java.util.zip.Adler32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** {@code java.util.zip} with the rules of {@link DeflateContext}. Both halves are created when first needed. */
final class JavaContext extends AbstractContext {
    private static final int FDICT = 0x20;
    private static final int STORED_BLOCK_MAX = 65535;

    private final byte[] probe = new byte[1];
    private Deflater deflater;
    private Inflater inflater;

    JavaContext(int level) {
        super(level);
    }

    @Override
    boolean supportsRawAddresses() {
        return false;
    }

    @Override
    int compress(ByteBuffer src, ByteBuffer dst) {
        if (this.deflater == null) {
            this.deflater = new Deflater(level());
        }
        Deflater d = this.deflater;
        int srcStart = src.position();
        int dstStart = dst.position();
        try {
            d.setInput(src);
            d.finish();
            while (!d.finished()) {
                if (d.deflate(dst) == 0 && !d.finished()) {
                    src.position(srcStart);
                    dst.position(dstStart);
                    return store(src, dst);
                }
            }
            return dst.position() - dstStart;
        } finally {
            d.reset(); // also lets go of the source buffer
        }
    }

    /**
     * Writes the data uncompressed, if at least that fits. Which zlib the JDK uses depends on the build, and so does its
     * worst case; with this, {@link Deflate#zlibBound} holds for all of them.
     */
    private static int store(ByteBuffer src, ByteBuffer dst) {
        int length = src.remaining();
        long size = length + 5L * Math.max((length + STORED_BLOCK_MAX - 1L) / STORED_BLOCK_MAX, 1) + 6;
        if (size > dst.remaining()) {
            return 0;
        }
        Adler32 adler = new Adler32();
        adler.update(src.duplicate());
        dst.put((byte) 0x78).put((byte) 0x01);
        do {
            int block = Math.min(src.remaining(), STORED_BLOCK_MAX);
            boolean last = block == src.remaining();
            dst.put((byte) (last ? 1 : 0));
            dst.put((byte) block).put((byte) (block >> 8));
            dst.put((byte) ~block).put((byte) (~block >> 8));
            ByteBuffer part = src.duplicate();
            part.limit(part.position() + block);
            dst.put(part);
            src.position(src.position() + block);
        } while (src.hasRemaining());
        int sum = (int) adler.getValue();
        dst.put((byte) (sum >> 24)).put((byte) (sum >> 16)).put((byte) (sum >> 8)).put((byte) sum);
        return (int) size;
    }

    @Override
    int decompress(ByteBuffer src, ByteBuffer dst) throws DataFormatException {
        if (src.remaining() < 2) {
            throw new DataFormatException("truncated zlib header");
        }
        // Inflater makes no progress on such a stream, so it must not get to see one.
        if ((src.get(src.position() + 1) & FDICT) != 0) {
            throw new DataFormatException("the stream needs a preset dictionary");
        }
        if (this.inflater == null) {
            this.inflater = new Inflater();
        }
        Inflater i = this.inflater;
        int expected = dst.remaining();
        try {
            i.setInput(src);
            while (dst.hasRemaining()) {
                if (i.inflate(dst) == 0) {
                    throw new DataFormatException(i.finished()
                            ? "decompressed to fewer than " + expected + " bytes"
                            : "truncated zlib stream");
                }
            }
            // The output is full, but the end of the stream and its checksum may not have been read yet.
            if (!i.finished() && i.inflate(this.probe) > 0) {
                throw new DataFormatException("decompressed to more than " + expected + " bytes");
            }
            if (!i.finished()) {
                throw new DataFormatException("truncated zlib stream");
            }
            return (int) i.getBytesRead();
        } finally {
            i.reset(); // also lets go of the source buffer
        }
    }

    @Override
    int compressAddress(long src, int srcLength, long dst, int dstCapacity) {
        throw new UnsupportedOperationException();
    }

    @Override
    int decompressAddress(long src, int srcLength, long dst, int expectedLength) {
        throw new UnsupportedOperationException();
    }

    @Override
    void free() {
        if (this.deflater != null) {
            this.deflater.end();
        }
        if (this.inflater != null) {
            this.inflater.end();
        }
    }
}
