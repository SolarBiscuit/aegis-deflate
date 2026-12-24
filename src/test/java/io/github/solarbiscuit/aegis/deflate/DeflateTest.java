package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.DataFormatException;

import org.junit.jupiter.api.Test;

class DeflateTest {
    @Test
    void theExampleInTheDocumentationWorks() throws DataFormatException {
        byte[] data = TestData.text(4000);
        try (DeflateContext ctx = Deflate.createContext(Deflate.DEFAULT_LEVEL)) {
            byte[] out = new byte[Deflate.zlibBound(data.length)];
            int size = ctx.zlibCompress(data, 0, data.length, out, 0, out.length);
            byte[] back = new byte[data.length];
            ctx.zlibDecompress(out, 0, size, back, 0, back.length);
            assertArrayEquals(data, back);
        }
    }

    @Test
    void zlibBound() {
        assertEquals(11, Deflate.zlibBound(0));
        assertEquals(5011, Deflate.zlibBound(5000));
        assertEquals(5017, Deflate.zlibBound(5001));
        assertEquals((1 << 20) + 1056, Deflate.zlibBound(1 << 20));
        assertThrows(IllegalArgumentException.class, () -> Deflate.zlibBound(-1));
        assertThrows(IllegalArgumentException.class, () -> Deflate.zlibBound(Integer.MAX_VALUE));
        int largest = 2_145_338_301; // the last length whose bound is still an int
        assertTrue(Deflate.zlibBound(largest) > 0);
        assertThrows(IllegalArgumentException.class, () -> Deflate.zlibBound(largest + 1));
    }

    @Test
    void theBackendIsChosenOnceAndReported() {
        assertSame(Deflate.backend(), Deflate.backend());
        Deflate.LoadReport report = Deflate.loadReport();
        assertEquals(Deflate.backend().isNative(), !report.backend().equals("java"));
        assertFalse(report.failures().containsKey(report.backend()));
        assertThrows(UnsupportedOperationException.class, () -> report.failures().put("x", "y"));
        assertTrue(report.toString().contains(report.platform()));
        report.failures().forEach((name, why) -> assertTrue(report.toString().contains(name + " not used: " + why)));
    }

    /** A class that becomes public by accident can never be taken back. */
    @Test
    void onlyThePlannedTypesArePublic() throws IOException, URISyntaxException, ClassNotFoundException {
        Path classes = Path.of(Deflate.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String folder = Deflate.class.getPackageName().replace('.', '/');
        Set<String> found = new TreeSet<>();
        try (FileSystem jar = Files.isDirectory(classes) ? null : FileSystems.newFileSystem(classes); // CI tests the jar
                Stream<Path> files = Files.list(jar == null ? classes.resolve(folder) : jar.getPath(folder))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                String name = file.getFileName().toString().replace(".class", "");
                if (!name.equals("package-info") && Modifier.isPublic(Class.forName(Deflate.class.getPackageName() + "." + name, false, Deflate.class.getClassLoader()).getModifiers())) {
                    found.add(name);
                }
            }
        }
        assertEquals(new TreeSet<>(Set.of("Deflate", "Deflate$LoadReport", "DeflateBackend", "DeflateContext", "NativeCounters")), found);
    }
}
