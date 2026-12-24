package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.DataFormatException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What cannot be provoked with a real library, and the copying of heap memory. */
class NativeContextTest {
    /** A library that answers what the test wants. */
    private static final class Fake extends NativeCalls {
        long context = 1;
        long result;
        int freed;

        @Override
        String kind() {
            return "fake";
        }

        @Override
        int abi() {
            return ABI;
        }

        @Override
        long newCompressor(int level) {
            return this.context;
        }

        @Override
        long newDecompressor() {
            return this.context;
        }

        @Override
        void freeCompressor(long compressor) {
            this.freed++;
        }

        @Override
        void freeDecompressor(long decompressor) {
            this.freed++;
        }

        @Override
        long compress(long compressor, long in, long inLength, long out, long capacity) {
            return this.result;
        }

        @Override
        long decompress(long decompressor, long in, long inLength, long out, long expected) {
            return this.result;
        }

        @Override
        long compress(long compressor, ByteBuffer in, ByteBuffer out) {
            return this.result;
        }

        @Override
        long decompress(long decompressor, ByteBuffer in, ByteBuffer out) {
            return this.result;
        }
    }

    @Test
    void c8_noMemoryIsNotTheDatasFault() {
        Fake fake = new Fake();
        fake.context = 0;
        try (DeflateContext ctx = new NativeBackend(fake).createContext(6)) {
            byte[] a = new byte[100];
            assertThrows(OutOfMemoryError.class, () -> ctx.zlibCompress(a, 0, 100, new byte[200], 0, 200));
            assertThrows(OutOfMemoryError.class, () -> ctx.zlibDecompress(a, 0, 100, new byte[200], 0, 200));
            assertThrows(OutOfMemoryError.class, () -> ctx.zlibCompressAddress(1, 1, 1, 1));
            assertThrows(OutOfMemoryError.class, () -> ctx.zlibDecompressAddress(1, 1, 1, 1));
        }
        assertEquals(0, fake.freed, "nothing was created");
    }

    @Test
    void c8_errorsKeepTheirMeaning() {
        Fake fake = new Fake();
        try (DeflateContext ctx = new NativeBackend(fake).createContext(6)) {
            for (int bad : new int[] {-1, -2, -3}) {
                fake.result = bad;
                assertThrows(DataFormatException.class, () -> ctx.zlibDecompressAddress(1, 1, 1, 1));
            }
            fake.result = -4; // our own mistake must not look like bad data
            assertThrows(IllegalStateException.class, () -> ctx.zlibDecompressAddress(1, 1, 1, 1));
            assertThrows(IllegalStateException.class, () -> ctx.zlibCompressAddress(1, 1, 1, 1));
        }
        assertEquals(2, fake.freed);
    }

    @Test
    void onlyTheHalfThatWasUsedIsFreed() {
        Fake fake = new Fake();
        try (DeflateContext ctx = new NativeBackend(fake).createContext(6)) {
            ctx.zlibCompressAddress(1, 1, 1, 1);
            ctx.zlibCompressAddress(1, 1, 1, 1);
        }
        assertEquals(1, fake.freed);
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void arraysOfChangingSizes(DeflateBackend backend) throws DataFormatException {
        try (DeflateContext ctx = backend.createContext(1)) {
            // Up and down over the sizes where the copies grow, are reused, and stop being reused.
            for (int length : new int[] {10, 4096, 4097, 100, 1 << 20, 0, 4 << 20, (4 << 20) + 1, 5000, 9 << 20, 70000}) {
                byte[] data = TestData.text(length);
                byte[] packed = new byte[Deflate.zlibBound(length) + 20];
                int size = ctx.zlibCompress(data, 0, length, packed, 9, packed.length - 9);
                assertArrayEquals(data, TestData.jdkDecompress(Arrays.copyOfRange(packed, 9, 9 + size), length), "length " + length);
                byte[] back = new byte[length + 7];
                assertEquals(size, ctx.zlibDecompress(packed, 9, size, back, 7, length));
                assertArrayEquals(data, Arrays.copyOfRange(back, 7, back.length));
            }
        }
    }
}
