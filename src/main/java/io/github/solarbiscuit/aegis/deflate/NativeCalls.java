package io.github.solarbiscuit.aegis.deflate;

import java.nio.ByteBuffer;

/**
 * The calls into the C layer, {@code native/src/aegis_deflate.c}. One implementation goes through JNI, one through the Foreign Function &amp;
 * Memory API. Lengths and results are the C layer's: a negative result is one of the errors below.
 */
abstract class NativeCalls {
    /** Must match {@code ABI} in the C layer. */
    static final int ABI = 1;

    static final int BAD_DATA = -1;
    static final int TOO_SHORT = -2;
    static final int TOO_LONG = -3;

    /** {@code "ffm"} or {@code "jni"}. */
    abstract String kind();

    abstract int abi();

    /** Returns 0 if there is no memory left. */
    abstract long newCompressor(int level);

    abstract long newDecompressor();

    abstract void freeCompressor(long compressor);

    abstract void freeDecompressor(long decompressor);

    abstract long compress(long compressor, long in, long inLength, long out, long capacity);

    abstract long decompress(long decompressor, long in, long inLength, long out, long expected);

    /** From position to limit. Both buffers are direct; the positions do not move. */
    abstract long compress(long compressor, ByteBuffer in, ByteBuffer out);

    /** The remaining space of {@code out} is the expected length. Both buffers are direct; the positions do not move. */
    abstract long decompress(long decompressor, ByteBuffer in, ByteBuffer out);
}
