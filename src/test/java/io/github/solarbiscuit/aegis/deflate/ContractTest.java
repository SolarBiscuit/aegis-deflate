package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.zip.DataFormatException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The rules of the architecture document, section 4, for every backend. A test's name starts with its rule. */
class ContractTest {
    private static final byte GUARD = 0x5A;
    private static final List<IntFunction<ByteBuffer>> BUFFERS = List.of(ByteBuffer::allocate, ByteBuffer::allocateDirect);

    private long liveBefore;

    @BeforeEach
    void countBefore() {
        this.liveBefore = NativeCounters.live();
    }

    @AfterEach
    void nothingLeaked() {
        assertEquals(this.liveBefore, NativeCounters.live(), "contexts left open");
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c1_zeroWhenTheOutputDoesNotFit(DeflateBackend backend) {
        try (DeflateContext ctx = backend.createContext(6)) {
            byte[] data = TestData.text(5000);
            byte[] out = new byte[Deflate.zlibBound(data.length)];
            int size = ctx.zlibCompress(data, 0, data.length, out, 0, out.length);
            assertTrue(size > 0 && size < data.length);
            for (int capacity : new int[] {0, 1, 5, 6, 7, size / 2, size - 1}) {
                assertEquals(0, ctx.zlibCompress(data, 0, data.length, out, 0, capacity), "capacity " + capacity);
            }
            assertEquals(size, ctx.zlibCompress(data, 0, data.length, out, 0, size), "the exact size is enough");
            assertArrayEquals(data, TestData.jdkDecompress(Arrays.copyOf(out, size), data.length));
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c2_theBoundAlwaysFits(DeflateBackend backend) {
        for (int level = Deflate.MIN_LEVEL; level <= Deflate.MAX_LEVEL; level++) {
            try (DeflateContext ctx = backend.createContext(level)) {
                for (int length : TestData.edgeLengths()) {
                    for (byte[] data : new byte[][] {TestData.random(length), TestData.highBytes(length), TestData.text(length)}) {
                        byte[] out = new byte[Deflate.zlibBound(length)];
                        int size = ctx.zlibCompress(data, 0, length, out, 0, out.length);
                        assertTrue(size > 0, "level " + level + ", length " + length);
                        assertArrayEquals(data, TestData.jdkDecompress(Arrays.copyOf(out, size), length));
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    @Tag("large")
    void c2_theBoundFitsLargeData(DeflateBackend backend) {
        for (int length : new int[] {1 << 20, 4 << 20, 16 << 20}) {
            byte[] data = TestData.random(length);
            // Every level, side by side: a context belongs to one thread, but contexts are independent.
            IntStream.rangeClosed(Deflate.MIN_LEVEL, Deflate.MAX_LEVEL).parallel().forEach(level -> {
                byte[] out = new byte[Deflate.zlibBound(length)];
                try (DeflateContext ctx = backend.createContext(level)) {
                    int size = ctx.zlibCompress(data, 0, length, out, 0, out.length);
                    assertTrue(size > 0, "level " + level + ", length " + length);
                    assertArrayEquals(data, TestData.jdkDecompress(Arrays.copyOf(out, size), length));
                }
            });
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c3_exactlyTheExpectedLength(DeflateBackend backend) throws DataFormatException {
        try (DeflateContext ctx = backend.createContext(6)) {
            for (int length : new int[] {1, 2, 300, 5000, 70000}) {
                byte[] data = TestData.text(length);
                byte[] stream = TestData.jdkCompress(data, 6);
                byte[] out = new byte[length + 100];
                Arrays.fill(out, GUARD);
                ctx.zlibDecompress(stream, 0, stream.length, out, 0, length);
                assertArrayEquals(data, Arrays.copyOf(out, length));
                for (int wrong : new int[] {0, length - 1, length + 1, length + 100}) {
                    Arrays.fill(out, GUARD);
                    assertThrows(DataFormatException.class, () -> ctx.zlibDecompress(stream, 0, stream.length, out, 0, wrong),
                            length + " bytes, expected " + wrong);
                    for (int i = wrong; i < out.length; i++) {
                        assertEquals(GUARD, out[i], "written behind the expected length, at " + i);
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c4_returnsTheBytesUsedAndAllowsMoreBehind(DeflateBackend backend) throws DataFormatException {
        try (DeflateContext ctx = backend.createContext(6)) {
            for (int length : new int[] {0, 1, 300, 70000}) {
                byte[] data = TestData.text(length);
                byte[] stream = TestData.jdkCompress(data, 6);
                byte[] out = new byte[length];
                for (int extra : new int[] {0, 1, 7, 5000}) {
                    byte[] longer = Arrays.copyOf(stream, stream.length + extra);
                    Arrays.fill(longer, stream.length, longer.length, GUARD);
                    assertEquals(stream.length, ctx.zlibDecompress(longer, 0, longer.length, out, 0, length), "extra " + extra);
                    assertArrayEquals(data, out);
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c5_presetDictionaryIsRefusedAtOnce(DeflateBackend backend) {
        try (DeflateContext ctx = backend.createContext(6)) {
            byte[] stream = TestData.jdkCompress(TestData.text(300), 6);
            stream[1] = (byte) (0x20 + (31 - (0x7820 % 31)) % 31); // FDICT set, header checksum right
            assertEquals(0, ((stream[0] & 0xFF) << 8 | stream[1] & 0xFF) % 31);
            Assertions.assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
                DataFormatException e = assertThrows(DataFormatException.class, () -> ctx.zlibDecompress(stream, 0, stream.length, new byte[300], 0, 300));
                if (!backend.isNative()) {
                    assertTrue(e.getMessage().contains("dictionary"), e.getMessage());
                }
            });
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c5_damagedStreamsAreRefusedAndTheContextStaysUsable(DeflateBackend backend) throws DataFormatException {
        try (DeflateContext ctx = backend.createContext(6)) {
            byte[] data = TestData.text(300);
            byte[] stream = TestData.jdkCompress(data, 6);
            byte[] out = new byte[data.length];
            for (int cut = 0; cut < stream.length; cut++) {
                int length = cut;
                assertThrows(DataFormatException.class, () -> ctx.zlibDecompress(stream, 0, length, out, 0, out.length), "cut at " + cut);
            }
            for (int at : new int[] {0, 1, stream.length - 4, stream.length - 1}) {
                byte[] bad = stream.clone();
                bad[at] ^= 0x11;
                assertThrows(DataFormatException.class, () -> ctx.zlibDecompress(bad, 0, bad.length, out, 0, out.length), "changed at " + at);
            }
            assertEquals(stream.length, ctx.zlibDecompress(stream, 0, stream.length, out, 0, out.length));
            assertArrayEquals(data, out);
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c6_positionsMoveOnlyOnSuccess(DeflateBackend backend) throws DataFormatException {
        byte[] data = TestData.text(3000);
        try (DeflateContext ctx = backend.createContext(6)) {
            for (IntFunction<ByteBuffer> srcKind : BUFFERS) {
                for (IntFunction<ByteBuffer> dstKind : BUFFERS) {
                    // Slices with something in front and behind, so a forgotten offset shows.
                    ByteBuffer src = srcKind.apply(3100).position(40).slice();
                    src.position(10).mark();
                    src.put(data).limit(src.position()).reset();
                    ByteBuffer dst = dstKind.apply(6000).position(20).slice().position(30);

                    ByteBuffer small = dst.duplicate().limit(35);
                    assertEquals(0, ctx.zlibCompress(src, small));
                    assertEquals(List.of(10, 30), List.of(src.position(), small.position()), "after 0");

                    int size = ctx.zlibCompress(src.asReadOnlyBuffer(), dst.duplicate());
                    assertEquals(size, ctx.zlibCompress(src, dst));
                    assertEquals(List.of(src.limit(), 30 + size), List.of(src.position(), dst.position()), "after compressing");

                    ByteBuffer stream = dst.duplicate().position(30); // the limit is far behind the stream
                    ByteBuffer back = srcKind.apply(4000).position(5);
                    assertThrows(DataFormatException.class, () -> ctx.zlibDecompress(stream, back, 2999));
                    assertEquals(List.of(30, 5), List.of(stream.position(), back.position()), "after an exception");
                    assertEquals(size, ctx.zlibDecompress(stream, back, 3000));
                    assertEquals(List.of(30 + size, 3005), List.of(stream.position(), back.position()), "after decompressing");
                    assertEquals(ByteBuffer.wrap(data), back.duplicate().flip().position(5));
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c7_badArgumentsAreRefused(DeflateBackend backend) {
        for (int level : new int[] {-1, 13, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> backend.createContext(level));
        }
        try (DeflateContext ctx = backend.createContext(6)) {
            byte[] a = new byte[10];
            byte[] b = new byte[100];
            for (int[] range : new int[][] {{-1, 5}, {0, 11}, {5, 6}, {11, 0}, {0, -1}, {5, Integer.MAX_VALUE}}) {
                assertThrows(IndexOutOfBoundsException.class, () -> ctx.zlibCompress(a, range[0], range[1], b, 0, 100));
                assertThrows(IndexOutOfBoundsException.class, () -> ctx.zlibCompress(b, 0, 100, a, range[0], range[1]));
                assertThrows(IndexOutOfBoundsException.class, () -> ctx.zlibDecompress(a, range[0], range[1], b, 0, 100));
                assertThrows(IndexOutOfBoundsException.class, () -> ctx.zlibDecompress(b, 0, 100, a, range[0], range[1]));
            }
            ByteBuffer src = ByteBuffer.allocate(10);
            ByteBuffer dst = ByteBuffer.allocate(100);
            assertThrows(ReadOnlyBufferException.class, () -> ctx.zlibCompress(src, dst.asReadOnlyBuffer()));
            assertThrows(ReadOnlyBufferException.class, () -> ctx.zlibDecompress(src, dst.asReadOnlyBuffer(), 5));
            // With nothing to write, the backend itself would not notice that it may not write.
            assertThrows(ReadOnlyBufferException.class, () -> ctx.zlibDecompress(src, dst.asReadOnlyBuffer(), 0));
            dst.position(20); // so that a negative length would still be a valid limit
            assertThrows(IllegalArgumentException.class, () -> ctx.zlibDecompress(src, dst, 81));
            assertThrows(IllegalArgumentException.class, () -> ctx.zlibDecompress(src, dst, -1));
            assertThrows(IllegalArgumentException.class, () -> ctx.zlibCompress(dst, dst));
            assertThrows(IllegalArgumentException.class, () -> ctx.zlibDecompress(dst, dst, 10));
            assertEquals(List.of(0, 20), List.of(src.position(), dst.position()), "a refused call moved a position");
            assertThrows(NullPointerException.class, () -> ctx.zlibCompress(null, dst));
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c9_closedContextsRefuseWorkAndCloseTwice(DeflateBackend backend) {
        long closedBefore = NativeCounters.closed();
        DeflateContext ctx = backend.createContext(6);
        assertEquals(this.liveBefore + 1, NativeCounters.live());
        byte[] a = new byte[100];
        ctx.zlibCompress(a, 0, 100, new byte[200], 0, 200);
        ctx.close();
        assertDoesNotThrow(ctx::close);
        assertEquals(closedBefore + 1, NativeCounters.closed(), "counted once");
        assertThrows(IllegalStateException.class, () -> ctx.zlibCompress(a, 0, 1, a, 1, 50));
        assertThrows(IllegalStateException.class, () -> ctx.zlibDecompress(a, 0, 10, a, 10, 50));
        assertThrows(IllegalStateException.class, () -> ctx.zlibCompress(ByteBuffer.allocate(1), ByteBuffer.allocate(50)));
        assertThrows(IllegalStateException.class, () -> ctx.zlibDecompress(ByteBuffer.allocate(1), ByteBuffer.allocate(50), 5));
        assertThrows(IllegalStateException.class, () -> ctx.zlibCompressAddress(0, 0, 0, 0));
        assertThrows(IllegalStateException.class, () -> ctx.zlibDecompressAddress(0, 0, 0, 0));
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c7_buffersOfClosedArenasAreRefused(DeflateBackend backend) throws ReflectiveOperationException {
        assumeTrue(Runtime.version().feature() >= 22);
        Class<?> arenas = Class.forName("java.lang.foreign.Arena");
        Object arena = arenas.getMethod("ofShared").invoke(null);
        Object memory = arenas.getMethod("allocate", long.class).invoke(arena, 1000L);
        ByteBuffer dead = (ByteBuffer) Class.forName("java.lang.foreign.MemorySegment").getMethod("asByteBuffer").invoke(memory);
        ByteBuffer alive = ByteBuffer.allocateDirect(1000);
        try (DeflateContext ctx = backend.createContext(6)) {
            assertTrue(ctx.zlibCompress(dead.duplicate(), alive.duplicate()) > 0, "works while the arena is open");
            arenas.getMethod("close").invoke(arena);
            assertThrows(IllegalStateException.class, () -> ctx.zlibCompress(dead.duplicate(), alive.duplicate()));
            assertThrows(IllegalStateException.class, () -> ctx.zlibCompress(alive.duplicate(), dead.duplicate()));
            assertThrows(IllegalStateException.class, () -> ctx.zlibDecompress(dead.duplicate(), alive.duplicate(), 1000));
            assertThrows(IllegalStateException.class, () -> ctx.zlibDecompress(alive.duplicate(), dead.duplicate(), 1000));
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c11_rawAddressesOnlyWhereSupported(DeflateBackend backend) throws DataFormatException {
        try (DeflateContext ctx = backend.createContext(6)) {
            if (backend.supportsRawAddresses()) {
                byte[] data = TestData.text(3000);
                ByteBuffer in = ByteBuffer.allocateDirect(3000).put(0, data);
                ByteBuffer packed = ByteBuffer.allocateDirect(Deflate.zlibBound(3000) + 50);
                ByteBuffer back = ByteBuffer.allocateDirect(3001);
                int size = ctx.zlibCompressAddress(TestData.address(in), 3000, TestData.address(packed), packed.capacity());
                assertTrue(size > 0 && size < 3000);
                assertEquals(0, ctx.zlibCompressAddress(TestData.address(in), 3000, TestData.address(back), size - 1));
                back.put(3000, GUARD);
                assertEquals(size, ctx.zlibDecompressAddress(TestData.address(packed), packed.capacity(), TestData.address(back), 3000));
                assertEquals(ByteBuffer.wrap(data), back.slice(0, 3000));
                assertEquals(GUARD, back.get(3000));
                assertThrows(DataFormatException.class, () -> ctx.zlibDecompressAddress(TestData.address(packed), size, TestData.address(back), 2999));
                assertThrows(IllegalArgumentException.class, () -> ctx.zlibCompressAddress(0, 1, 0, 0));
                assertThrows(IllegalArgumentException.class, () -> ctx.zlibCompressAddress(0, -1, 0, 0));
                assertThrows(IllegalArgumentException.class, () -> ctx.zlibDecompressAddress(0, 0, 0, 1));
            } else {
                assertThrows(UnsupportedOperationException.class, () -> ctx.zlibCompressAddress(1, 1, 1, 1));
                assertThrows(UnsupportedOperationException.class, () -> ctx.zlibDecompressAddress(1, 1, 1, 1));
            }
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void c12_emptyData(DeflateBackend backend) throws DataFormatException {
        try (DeflateContext ctx = backend.createContext(6)) {
            byte[] out = new byte[Deflate.zlibBound(0)];
            int size = ctx.zlibCompress(new byte[0], 0, 0, out, 0, out.length);
            assertTrue(size > 0);
            assertEquals(size, ctx.zlibDecompress(out, 0, size, new byte[0], 0, 0));
            assertThrows(DataFormatException.class, () -> ctx.zlibDecompress(new byte[0], 0, 0, new byte[0], 0, 0));
        }
    }

    @ParameterizedTest
    @MethodSource("io.github.solarbiscuit.aegis.deflate.TestData#backends")
    void levelsAboveTheLimitUseTheLimit(DeflateBackend backend) {
        for (int level = Deflate.MIN_LEVEL; level <= Deflate.MAX_LEVEL; level++) {
            try (DeflateContext ctx = backend.createContext(level)) {
                assertEquals(Math.min(level, backend.maxLevel()), ctx.level());
            }
        }
    }
}
