package io.github.solarbiscuit.aegis.deflate;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Started by {@link LoaderTest} in a JVM of its own, because a library can only be loaded for the first time once. */
public final class LoaderProbe {
    private LoaderProbe() {
    }

    /** Prints the load report after a round trip. With a number: for that many class loaders, each with its own copy of the library's classes. */
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println(use());
            return;
        }
        List<URL> urls = new ArrayList<>();
        for (String part : System.getProperty("java.class.path").split(System.getProperty("path.separator"))) {
            urls.add(Path.of(part).toUri().toURL());
        }
        for (int i = 0; i < Integer.parseInt(args[0]); i++) {
            // Never closed: the library stays loaded as long as its class loader.
            ClassLoader own = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
            System.out.println(own.loadClass(LoaderProbe.class.getName()).getMethod("use").invoke(null));
        }
    }

    /** Compresses and decompresses with whatever was chosen. */
    public static String use() throws Exception {
        byte[] data = new byte[20000]; // not from TestData, which loads every backend
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * i >> 7);
        }
        try (DeflateContext ctx = Deflate.createContext(6)) {
            byte[] packed = new byte[Deflate.zlibBound(data.length)];
            byte[] back = new byte[data.length];
            int size = ctx.zlibCompress(data, 0, data.length, packed, 0, packed.length);
            ctx.zlibDecompress(packed, 0, size, back, 0, back.length);
            if (!java.util.Arrays.equals(data, back)) {
                throw new AssertionError("round trip");
            }
        }
        return Deflate.loadReport().toString();
    }
}
