package io.github.solarbiscuit.aegis.deflate;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Proves that a loaded library works before anything else uses it. */
final class SelfTest {
    /** {@code "aegis-deflate "} four times, compressed by the JDK's zlib. */
    private static final int[] STREAM = {
        0x78, 0x9c, 0x4b, 0x4c, 0x4d, 0xcf, 0x2c, 0xd6, 0x4d, 0x49, 0x4d, 0xcb, 0x49, 0x2c, 0x49, 0x55, 0x48, 0x24, 0x9a, 0x07, 0x00, 0x52, 0x8a, 0x14, 0xad};
    private static final int SIZE = 4096;

    private SelfTest() {
    }

    /** Throws if anything is not as it should be. */
    static void run(NativeCalls calls) {
        check(calls.abi() == NativeCalls.ABI, "the library is from another version of aegis-deflate");
        long compressor = calls.newCompressor(Deflate.DEFAULT_LEVEL);
        long decompressor = calls.newDecompressor();
        try {
            if (compressor == 0 || decompressor == 0) {
                throw new OutOfMemoryError("no native memory for the self-test of libdeflate");
            }
            knownStream(calls, decompressor);
            roundTrip(calls, compressor, decompressor);
        } finally {
            if (compressor != 0) {
                calls.freeCompressor(compressor);
            }
            if (decompressor != 0) {
                calls.freeDecompressor(decompressor);
            }
        }
    }

    private static void knownStream(NativeCalls calls, long decompressor) {
        byte[] text = "aegis-deflate ".repeat(4).getBytes(StandardCharsets.US_ASCII);
        ByteBuffer in = ByteBuffer.allocateDirect(STREAM.length);
        for (int b : STREAM) {
            in.put((byte) b);
        }
        in.flip();
        ByteBuffer out = ByteBuffer.allocateDirect(text.length);
        check(calls.decompress(decompressor, in, out) == STREAM.length && out.equals(ByteBuffer.wrap(text)), "cannot read a known stream");
        in.put(STREAM.length - 1, (byte) ~STREAM[STREAM.length - 1]);
        check(calls.decompress(decompressor, in, out) == NativeCalls.BAD_DATA, "does not notice a wrong checksum");
    }

    private static void roundTrip(NativeCalls calls, long compressor, long decompressor) {
        ByteBuffer data = ByteBuffer.allocateDirect(SIZE);
        for (int i = 0; i < SIZE; i++) {
            data.put(i, (byte) (i % 7 == 0 ? i * 31 >> 3 : i % 23));
        }
        ByteBuffer packed = ByteBuffer.allocateDirect(Deflate.zlibBound(SIZE));
        long size = calls.compress(compressor, data, packed);
        check(size > 0 && size < SIZE, "cannot compress");
        ByteBuffer back = ByteBuffer.allocateDirect(SIZE);
        check(calls.decompress(decompressor, packed, back) == size && back.equals(data), "does not give back what was compressed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new IllegalStateException("self-test: " + what);
        }
    }
}
