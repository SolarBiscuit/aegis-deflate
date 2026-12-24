package io.github.solarbiscuit.aegis.deflate;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Test data, and zlib done without the library so that it cannot confirm its own mistakes. */
final class TestData {
    private TestData() {
    }

    /** Every backend that can run here: all of them get all contract tests. {@link LoadedBackendTest} checks that none is missing. */
    private static final List<DeflateBackend> BACKENDS = Stream.of("java", "jni", "ffm")
            .map(NativeLoader::choose)
            .map(NativeLoader.Choice::backend)
            .distinct() // a native backend that does not load ends at the one for Java
            .toList();

    static Stream<DeflateBackend> backends() {
        return BACKENDS.stream();
    }

    /** The address of a direct buffer's memory, read in the way that the running Java version still allows. */
    static long address(ByteBuffer direct) {
        try {
            if (Runtime.version().feature() >= 22) {
                Class<?> segment = Class.forName("java.lang.foreign.MemorySegment");
                Object memory = segment.getMethod("ofBuffer", Buffer.class).invoke(null, direct);
                return (long) segment.getMethod("address").invoke(memory);
            }
            Class<?> type = Class.forName("sun.misc.Unsafe");
            Field field = type.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            long offset = (long) type.getMethod("objectFieldOffset", Field.class).invoke(unsafe, Buffer.class.getDeclaredField("address"));
            return (long) type.getMethod("getLong", Object.class, long.class).invoke(unsafe, direct, offset) + direct.position();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static byte[] text(int length) {
        byte[] words = "the quick brown fox jumps over the lazy dog, minecraft:stone[facing=north] ".getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[length];
        Random random = new Random(length);
        for (int i = 0; i < length; i++) {
            out[i] = random.nextInt(20) == 0 ? (byte) random.nextInt(256) : words[i % words.length];
        }
        return out;
    }

    static byte[] random(int length) {
        byte[] out = new byte[length];
        new Random(31L * length + 7).nextBytes(out);
        return out;
    }

    /** Bytes 144 to 255 without repeats nearby: nine bits each in deflate's fixed code, the worst case for a fast compressor. */
    static byte[] highBytes(int length) {
        byte[] out = new byte[length];
        Random random = new Random(length);
        for (int i = 0; i < length; i++) {
            out[i] = (byte) (144 + random.nextInt(112));
        }
        return out;
    }

    static byte[] jdkCompress(byte[] data, int level) {
        Deflater d = new Deflater(level);
        try {
            d.setInput(data);
            d.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            while (!d.finished()) {
                out.write(chunk, 0, d.deflate(chunk));
            }
            return out.toByteArray();
        } finally {
            d.end();
        }
    }

    /** Decompresses with the JDK and checks that nothing is left over. */
    static byte[] jdkDecompress(byte[] stream, int length) {
        Inflater i = new Inflater();
        try {
            i.setInput(stream);
            byte[] out = new byte[length + 1];
            int n = i.inflate(out);
            if (n == length && !i.finished()) {
                n += i.inflate(out, n, 1);
            }
            if (n != length || !i.finished() || i.getRemaining() != 0) {
                throw new AssertionError("got " + n + " of " + length + " bytes, finished " + i.finished() + ", left " + i.getRemaining());
            }
            return java.util.Arrays.copyOf(out, length);
        } catch (DataFormatException e) {
            throw new AssertionError(e);
        } finally {
            i.end();
        }
    }

    /** Lengths around everything that has an edge: empty, tiny, libdeflate's 5,000, zlib's 16 K, stored blocks' 65,535. */
    static List<Integer> edgeLengths() {
        return Stream.concat(
                java.util.stream.IntStream.rangeClosed(0, 70).boxed(),
                Stream.of(5000, 10000, 16383, 32768, 65535, 131070, 200000).flatMap(n -> Stream.of(n - 1, n, n + 1))).toList();
    }
}
