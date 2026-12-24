package io.github.solarbiscuit.aegis.deflate;

import java.nio.ByteBuffer;
import java.util.zip.DataFormatException;

/** libdeflate with the rules of {@link DeflateContext}. The compressor and the decompressor are created when first needed. */
final class NativeContext extends AbstractContext {
    private static final int SMALLEST_STAGE = 4096;
    /** Copies of up to this size reuse a buffer. A larger one would hold too much memory for a single large packet. */
    private static final int LARGEST_STAGE = 4 << 20;

    private final NativeCalls calls;
    private long compressor;
    private long decompressor;
    private ByteBuffer stagedIn;
    private ByteBuffer stagedOut;

    NativeContext(int level, NativeCalls calls) {
        super(level);
        this.calls = calls;
    }

    @Override
    boolean supportsRawAddresses() {
        return true;
    }

    private long compressor() {
        if (this.compressor == 0) {
            this.compressor = this.calls.newCompressor(level());
            if (this.compressor == 0) {
                throw new OutOfMemoryError("no native memory for a libdeflate compressor, level " + level());
            }
        }
        return this.compressor;
    }

    private long decompressor() {
        if (this.decompressor == 0) {
            this.decompressor = this.calls.newDecompressor();
            if (this.decompressor == 0) {
                throw new OutOfMemoryError("no native memory for a libdeflate decompressor");
            }
        }
        return this.decompressor;
    }

    @Override
    int compressAddress(long src, int srcLength, long dst, int dstCapacity) {
        return written(this.calls.compress(compressor(), src, srcLength, dst, dstCapacity));
    }

    @Override
    int decompressAddress(long src, int srcLength, long dst, int expectedLength) throws DataFormatException {
        return used(this.calls.decompress(decompressor(), src, srcLength, dst, expectedLength), expectedLength);
    }

    @Override
    int compress(ByteBuffer src, ByteBuffer dst) {
        long c = compressor();
        ByteBuffer in = src.isDirect() ? src : stageInput(src);
        if (dst.isDirect()) {
            return written(this.calls.compress(c, in, dst));
        }
        // More space than the worst case is never used, so a large array does not need an equally large copy.
        ByteBuffer out = stageOutput((int) Math.min(dst.remaining(), Deflate.zlibBoundOf(src.remaining())));
        int size = written(this.calls.compress(c, in, out));
        dst.put(out.limit(size));
        return size;
    }

    @Override
    int decompress(ByteBuffer src, ByteBuffer dst) throws DataFormatException {
        long d = decompressor();
        int expected = dst.remaining();
        ByteBuffer in = src.isDirect() ? src : stageInput(src);
        if (dst.isDirect()) {
            return used(this.calls.decompress(d, in, dst), expected);
        }
        ByteBuffer out = stageOutput(expected);
        int used = used(this.calls.decompress(d, in, out), expected);
        dst.put(out);
        return used;
    }

    /** Copies heap memory to where native code may read it for as long as it likes. */
    private ByteBuffer stageInput(ByteBuffer src) {
        int length = src.remaining();
        ByteBuffer stage = stage(this.stagedIn, length);
        if (stage.capacity() <= LARGEST_STAGE) {
            this.stagedIn = stage;
        }
        stage.put(src.duplicate()); // keeps the source's position for the caller
        return stage.flip();
    }

    private ByteBuffer stageOutput(int length) {
        ByteBuffer stage = stage(this.stagedOut, length);
        if (stage.capacity() <= LARGEST_STAGE) {
            this.stagedOut = stage;
        }
        return stage;
    }

    /** Doubling keeps the number of buffers small that wait for the garbage collector to free their memory. */
    private static ByteBuffer stage(ByteBuffer current, int length) {
        if (current != null && current.capacity() >= length) {
            return current.clear().limit(length);
        }
        int size = length > LARGEST_STAGE ? length : Math.max(SMALLEST_STAGE, Integer.highestOneBit(Math.max(length, 1) * 2 - 1));
        return ByteBuffer.allocateDirect(size).limit(length);
    }

    private static int written(long result) {
        if (result < 0) {
            throw new IllegalStateException("the native library refused the arguments (" + result + ")");
        }
        return (int) result;
    }

    /** libdeflate can take missing or damaged bytes for a wrong length, so the messages do not claim more than it knows. */
    private static int used(long result, int expected) throws DataFormatException {
        if (result >= 0) {
            return (int) result;
        }
        String problem = switch ((int) result) {
            case NativeCalls.BAD_DATA -> "damaged or truncated zlib stream";
            case NativeCalls.TOO_SHORT -> "decompressed to fewer than " + expected + " bytes, or damaged";
            case NativeCalls.TOO_LONG -> "decompressed to more than " + expected + " bytes, or damaged";
            default -> throw new IllegalStateException("the native library refused the arguments (" + result + ")");
        };
        throw new DataFormatException(problem);
    }

    @Override
    void free() {
        long c = this.compressor;
        long d = this.decompressor;
        this.compressor = 0;
        this.decompressor = 0;
        this.stagedIn = null;
        this.stagedOut = null;
        if (c != 0) {
            this.calls.freeCompressor(c);
        }
        if (d != 0) {
            this.calls.freeDecompressor(d);
        }
    }
}
