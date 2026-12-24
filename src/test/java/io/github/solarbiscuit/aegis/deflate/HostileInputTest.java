package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.zip.Adler32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import org.junit.jupiter.api.Test;

/** Damaged and made-up streams: no backend may crash or write too far, and all of them have to come to the same answer, except for {@link #RESERVED}. */
class HostileInputTest {
    /** Step S4 runs this with 10 million. */
    private static final int INPUTS = Integer.getInteger("aegis.test.hostile", 40_000);
    private static final int THREADS = Math.min(8, Runtime.getRuntime().availableProcessors());
    private static final int LARGEST = 3000;
    private static final int MARGIN = 64;
    private static final byte GUARD = 0x5A;
    /** Codes that the standard reserves. zlib refuses them with these messages, libdeflate reads them. Its checksum still has to match (contract, C5). */
    private static final Set<String> RESERVED = Set.of("invalid literal/length code", "invalid distance code", "too many length or distance symbols");
    private static final String[] KINDS = {"valid", "more bytes behind", "random", "random after a header", "bits flipped", "cut off", "wrong length", "two mixed",
        "bytes moved", "repaired checksum"};

    /** What one thread needs. */
    private static final class Worker {
        final List<DeflateBackend> backends = TestData.backends().toList();
        final List<DeflateContext> contexts = this.backends.stream().map(b -> b.createContext(6)).toList();
        final ByteBuffer in = ByteBuffer.allocateDirect(3 * LARGEST);
        final ByteBuffer out = ByteBuffer.allocateDirect(LARGEST + 2 * MARGIN);
        final byte[][] outputs = new byte[this.contexts.size()][];
        final Map<String, long[]> counts = new TreeMap<>();
        final Inflater raw = new Inflater(true);
        final Inflater wrapped = new Inflater();
        final byte[] scratch = new byte[LARGEST];
        final byte[][] plain = new byte[200][];
        final byte[][] packed = new byte[200][];

        Worker() {
            SplittableRandom random = new SplittableRandom(7);
            Deflater deflater = new Deflater();
            for (int i = 0; i < this.plain.length; i++) {
                int length = random.nextInt(i % 4 == 0 ? 40 : LARGEST);
                byte[] data = i % 3 == 0 ? TestData.random(length) : TestData.text(length);
                for (int k = 0; i % 3 == 2 && k < length; k++) {
                    data[k] = k >= 8 && random.nextInt(9) > 0 ? data[k - 8] : (byte) random.nextInt(16);
                }
                deflater.reset();
                deflater.setLevel(random.nextInt(10));
                deflater.setStrategy(random.nextInt(3)); // also Huffman codes only
                deflater.setInput(data);
                deflater.finish();
                byte[] buffer = new byte[2 * LARGEST];
                int size = 0;
                while (!deflater.finished()) { // the first call can return 0 after a change of strategy
                    size += deflater.deflate(buffer, size, buffer.length - size);
                }
                this.plain[i] = data;
                this.packed[i] = java.util.Arrays.copyOf(buffer, size);
            }
            deflater.end();
        }

        void run(long seed) {
            SplittableRandom random = new SplittableRandom(seed);
            int kind = random.nextInt(KINDS.length);
            int which = random.nextInt(this.packed.length);
            byte[] stream = this.packed[which].clone();
            int expected = this.plain[which].length;
            switch (kind) {
                case 1 -> stream = join(stream, stream.length, bytes(random, 1 + random.nextInt(50)), 0);
                case 2 -> stream = bytes(random, random.nextInt(200));
                case 3 -> {
                    stream = bytes(random, 2 + random.nextInt(200));
                    stream[0] = 0x78;
                    stream[1] = (byte) 0x9C;
                }
                case 4, 9 -> {
                    for (int flips = 1 + random.nextInt(4); flips > 0; flips--) {
                        // Often near the start, where the code tables are
                        int bit = random.nextInt(random.nextBoolean() ? Math.min(stream.length, 80) * 8 : stream.length * 8);
                        stream[bit / 8] ^= (byte) (1 << bit % 8);
                    }
                    if (kind == 9) {
                        stream[0] = 0x78;
                        stream[1] = (byte) 0x9C;
                        byte[] repaired = repair(stream);
                        if (repaired != null) {
                            stream = repaired;
                            expected = this.raw.getTotalOut();
                        }
                    }
                }
                case 5 -> stream = java.util.Arrays.copyOf(stream, random.nextInt(stream.length));
                case 6 -> expected = Math.max(0, Math.min(LARGEST, random.nextBoolean() ? random.nextInt(LARGEST) : expected - 3 + random.nextInt(7)));
                case 7 -> {
                    byte[] other = this.packed[random.nextInt(this.packed.length)];
                    stream = join(stream, random.nextInt(stream.length), other, random.nextInt(other.length));
                }
                case 8 -> {
                    int at = random.nextInt(stream.length);
                    stream = join(stream, at, stream, Math.max(0, Math.min(stream.length, at - 2 + random.nextInt(5))));
                }
                default -> {
                }
            }
            judge(KINDS[kind], stream, expected, seed);
        }

        /** With the right checksum, damage that zlib does not notice has to be accepted by all. Null if it does notice. */
        private byte[] repair(byte[] stream) {
            this.raw.reset();
            this.raw.setInput(stream, 2, stream.length - 2);
            try {
                int size = this.raw.inflate(this.scratch);
                if (!this.raw.finished()) {
                    return null;
                }
                Adler32 sum = new Adler32();
                sum.update(this.scratch, 0, size);
                int end = 2 + this.raw.getTotalIn();
                return ByteBuffer.wrap(java.util.Arrays.copyOf(stream, end + 4)).putInt(end, (int) sum.getValue()).array();
            } catch (DataFormatException e) {
                return null;
            }
        }

        private void judge(String kind, byte[] stream, int expected, long seed) {
            int first = 0;
            for (int b = 0; b < this.contexts.size(); b++) {
                // The stream ends where the buffer ends, the output has guards on both sides.
                int start = this.in.capacity() - stream.length;
                this.in.put(start, stream);
                for (int i = 0; i < MARGIN; i++) {
                    this.out.put(i, GUARD).put(MARGIN + expected + i, GUARD);
                }
                int used;
                try {
                    used = this.contexts.get(b).zlibDecompress(this.in.clear().position(start), this.out.clear().position(MARGIN), expected);
                    byte[] result = new byte[expected];
                    this.out.get(MARGIN, result);
                    this.outputs[b] = result;
                } catch (DataFormatException e) {
                    used = -1;
                }
                String where = kind + ", input " + seed + ", " + this.backends.get(b).name();
                for (int i = 0; i < MARGIN; i++) {
                    assertEquals(GUARD, this.out.get(i), where);
                    assertEquals(GUARD, this.out.get(MARGIN + expected + i), where);
                }
                if (b == 0) {
                    first = used;
                } else if (first < 0 && used >= 0 && usesReservedCodes(stream)) {
                    kind = "reserved codes";
                    first = used;
                    this.outputs[0] = this.outputs[b]; // the native ones still have to agree with each other
                } else {
                    assertEquals(first, used, where);
                    if (used >= 0 && !java.util.Arrays.equals(this.outputs[0], this.outputs[b])) {
                        throw new AssertionError("other output: " + where);
                    }
                }
            }
            this.counts.computeIfAbsent(kind, k -> new long[2])[first >= 0 ? 0 : 1]++;
        }

        private boolean usesReservedCodes(byte[] stream) {
            this.wrapped.reset();
            this.wrapped.setInput(stream);
            try {
                this.wrapped.inflate(this.scratch);
                return false;
            } catch (DataFormatException e) {
                return RESERVED.contains(e.getMessage());
            }
        }

        void close() {
            this.contexts.forEach(DeflateContext::close);
            this.raw.end();
            this.wrapped.end();
        }
    }

    private static byte[] bytes(SplittableRandom random, int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    /** The start of one stream and the end of another. */
    private static byte[] join(byte[] a, int aEnd, byte[] b, int bStart) {
        byte[] both = java.util.Arrays.copyOf(a, aEnd + b.length - bStart);
        System.arraycopy(b, bStart, both, aEnd, b.length - bStart);
        return both;
    }

    @Test
    void allBackendsAgree() {
        Map<String, long[]> total = new TreeMap<>();
        IntStream.range(0, THREADS).parallel().mapToObj(t -> {
            Worker worker = new Worker();
            for (int i = t; i < INPUTS; i += THREADS) {
                worker.run(i);
            }
            worker.close();
            return worker.counts;
        }).toList().forEach(counts -> counts.forEach((kind, n) -> total.merge(kind, n, (a, b) -> new long[] {a[0] + b[0], a[1] + b[1]})));
        if (INPUTS > 1_000_000) {
            total.forEach((kind, n) -> System.out.printf("%-22s accepted %9d  refused %9d%n", kind, n[0], n[1]));
        }
        total.remove("reserved codes");
        assertEquals(KINDS.length, total.size());
        assertEquals(0, total.get("valid")[1]);
        assertEquals(0, total.get("more bytes behind")[1]);
        assertEquals(0, total.get("cut off")[0]);
        assertEquals(true, total.get("repaired checksum")[0] > INPUTS / 200, "too few repaired streams");
    }
}
