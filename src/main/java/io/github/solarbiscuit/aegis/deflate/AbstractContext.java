package io.github.solarbiscuit.aegis.deflate;

import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.util.Objects;
import java.util.zip.DataFormatException;

/** Everything the backends have in common: argument checks, buffer positions, closing and counting. */
abstract sealed class AbstractContext implements DeflateContext permits JavaContext, NativeContext {
    private final int level;
    private boolean closed;

    AbstractContext(int level) {
        this.level = level;
        NativeCounters.countCreated();
    }

    /** Compresses between position and limit of both. Not necessarily direct. May move the positions: the buffers are private to the call. */
    abstract int compress(ByteBuffer src, ByteBuffer dst);

    /** Decompresses into {@code dst}, whose remaining space is the expected length. May move the positions. */
    abstract int decompress(ByteBuffer src, ByteBuffer dst) throws DataFormatException;

    abstract int compressAddress(long src, int srcLength, long dst, int dstCapacity);

    abstract int decompressAddress(long src, int srcLength, long dst, int expectedLength) throws DataFormatException;

    abstract boolean supportsRawAddresses();

    /** Called once. */
    abstract void free();

    @Override
    public final int level() {
        return this.level;
    }

    @Override
    public final int zlibCompressAddress(long src, int srcLength, long dst, int dstCapacity) {
        checkAddresses(src, srcLength, dst, dstCapacity);
        return compressAddress(src, srcLength, dst, dstCapacity);
    }

    @Override
    public final int zlibDecompressAddress(long src, int srcLength, long dst, int expectedLength) throws DataFormatException {
        checkAddresses(src, srcLength, dst, expectedLength);
        return decompressAddress(src, srcLength, dst, expectedLength);
    }

    @Override
    public final int zlibCompress(ByteBuffer src, ByteBuffer dst) {
        checkBuffers(src, dst);
        int written = compress(src.duplicate(), dst.duplicate());
        if (written > 0) {
            src.position(src.limit());
            dst.position(dst.position() + written);
        }
        return written;
    }

    @Override
    public final int zlibDecompress(ByteBuffer src, ByteBuffer dst, int expectedLength) throws DataFormatException {
        checkBuffers(src, dst);
        if (expectedLength < 0 || expectedLength > dst.remaining()) {
            throw new IllegalArgumentException("expected length " + expectedLength + ", but the output has room for " + dst.remaining());
        }
        ByteBuffer out = dst.duplicate();
        out.limit(out.position() + expectedLength);
        int used = decompress(src.duplicate(), out);
        src.position(src.position() + used);
        dst.position(dst.position() + expectedLength);
        return used;
    }

    @Override
    public final int zlibCompress(byte[] src, int srcOffset, int srcLength, byte[] dst, int dstOffset, int dstCapacity) {
        checkArrays(src, srcOffset, srcLength, dst, dstOffset, dstCapacity);
        return compress(ByteBuffer.wrap(src, srcOffset, srcLength), ByteBuffer.wrap(dst, dstOffset, dstCapacity));
    }

    @Override
    public final int zlibDecompress(byte[] src, int srcOffset, int srcLength, byte[] dst, int dstOffset, int expectedLength)
            throws DataFormatException {
        checkArrays(src, srcOffset, srcLength, dst, dstOffset, expectedLength);
        return decompress(ByteBuffer.wrap(src, srcOffset, srcLength), ByteBuffer.wrap(dst, dstOffset, expectedLength));
    }

    @Override
    public final void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        try {
            free();
        } finally {
            NativeCounters.countClosed();
        }
    }

    private void checkOpen() {
        if (this.closed) {
            throw new IllegalStateException("the context is closed");
        }
    }

    private void checkBuffers(ByteBuffer src, ByteBuffer dst) {
        checkOpen();
        Objects.requireNonNull(src, "src");
        if (dst.isReadOnly()) {
            throw new ReadOnlyBufferException();
        }
        if (src == dst) {
            throw new IllegalArgumentException("source and output are the same buffer");
        }
    }

    private void checkArrays(byte[] src, int srcOffset, int srcLength, byte[] dst, int dstOffset, int dstLength) {
        checkOpen();
        Objects.checkFromIndexSize(srcOffset, srcLength, src.length);
        Objects.checkFromIndexSize(dstOffset, dstLength, dst.length);
    }

    private void checkAddresses(long src, int srcLength, long dst, int dstLength) {
        checkOpen();
        if (!supportsRawAddresses()) {
            throw new UnsupportedOperationException("this backend cannot use raw addresses");
        }
        if (srcLength < 0 || dstLength < 0) {
            throw new IllegalArgumentException("negative length: " + srcLength + ", " + dstLength);
        }
        if (src == 0 && srcLength > 0 || dst == 0 && dstLength > 0) {
            throw new IllegalArgumentException("address 0 with a length above 0");
        }
    }
}
