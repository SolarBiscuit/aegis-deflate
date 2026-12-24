package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/** What only the {@code java.util.zip} backend does: storing data that {@code Deflater} cannot fit. */
class JavaBackendTest {
    @Test
    void storesWhatDeflaterCannotFit() {
        try (DeflateContext ctx = JavaBackend.INSTANCE.createContext(6)) {
            for (int length : new int[] {30_000, 65_535, 65_536, 200_000, 1 << 20}) {
                byte[] data = TestData.random(length);
                int stored = length + 5 * ((length + 65_534) / 65_535) + 6;
                byte[] out = new byte[stored];
                // Deflater needs more than this: it starts a new stored block at least every 32 KiB.
                assertEquals(stored, ctx.zlibCompress(data, 0, length, out, 0, stored), "length " + length);
                assertArrayEquals(data, TestData.jdkDecompress(out, length));
                assertEquals(0, ctx.zlibCompress(data, 0, length, out, 0, stored - 1), "one byte less does not fit");
                // The failed attempt must not leave anything behind in the context.
                byte[] text = TestData.text(1000);
                byte[] roomy = new byte[Deflate.zlibBound(1000)];
                int size = ctx.zlibCompress(text, 0, 1000, roomy, 0, roomy.length);
                assertArrayEquals(text, TestData.jdkDecompress(Arrays.copyOf(roomy, size), 1000));
            }
        }
    }
}
