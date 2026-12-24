package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.zip.DataFormatException;

import org.junit.jupiter.api.Test;

/** The fallback hides failures, so this says which backends have to be here. */
class LoadedBackendTest {
    /** Set by the runs that switch native code off, or choose a backend: what {@link Deflate#backend()} must be. */
    private static final String EXPECTED = System.getProperty("aegis.test.backend", Runtime.version().feature() >= 22 ? "ffm" : "jni");

    @Test
    void theExpectedBackendIsInUse() {
        assertEquals(EXPECTED, Deflate.loadReport().backend(), Deflate.loadReport().toString());
        assertEquals(!EXPECTED.equals("java"), Deflate.backend().isNative());
    }

    @Test
    void everyBackendOfThisJavaVersionIsTested() {
        List<String> names = TestData.backends().map(DeflateBackend::name).toList();
        List<String> all = Runtime.version().feature() >= 22
                ? List.of("java.util.zip", "libdeflate 1.27 (JNI)", "libdeflate 1.27 (FFM)")
                : List.of("java.util.zip", "libdeflate 1.27 (JNI)");
        assertEquals(EXPECTED.equals("java") ? List.of("java.util.zip") : all, names);
    }

    @Test
    void everyBackendReadsEveryOther() throws DataFormatException {
        for (int length : new int[] {0, 1, 255, 256, 5000, 65536, 1 << 20}) {
            byte[] data = TestData.text(length);
            byte[] packed = new byte[Deflate.zlibBound(length)];
            byte[] back = new byte[length];
            for (DeflateBackend from : TestData.backends().toList()) {
                for (int level = Deflate.MIN_LEVEL; level <= Deflate.MAX_LEVEL; level++) {
                    try (DeflateContext writer = from.createContext(level)) {
                        int size = writer.zlibCompress(data, 0, length, packed, 0, packed.length);
                        assertTrue(size > 0);
                        for (DeflateBackend to : TestData.backends().toList()) {
                            try (DeflateContext reader = to.createContext(6)) {
                                Arrays.fill(back, (byte) 0);
                                assertEquals(size, reader.zlibDecompress(packed, 0, size, back, 0, length), from.name() + " to " + to.name());
                                assertArrayEquals(data, back);
                            }
                        }
                    }
                }
            }
        }
    }
}
