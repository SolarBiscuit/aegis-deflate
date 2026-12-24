package io.github.solarbiscuit.aegis.deflate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Entry point. Picks the fastest backend that works on this system, once, on first use.
 *
 * <p>System properties, read at that moment:
 * <ul>
 * <li>{@code aegis.deflate.backend}: {@code ffm}, {@code jni} or {@code java}. Uses only this one, or Java if it does not work.</li>
 * <li>{@code aegis.deflate.dir}: the folder for the native library, instead of the user's cache folder. Nobody else may be able to write to it.</li>
 * <li>{@code aegis.deflate.library}: a library file to use instead of the bundled one.</li>
 * </ul>
 *
 * <p>Java 24 and newer print a warning when a library uses native code. {@code --enable-native-access=ALL-UNNAMED} turns it off.
 *
 * <pre>{@code
 * try (DeflateContext ctx = Deflate.createContext(Deflate.DEFAULT_LEVEL)) {
 *     byte[] out = new byte[Deflate.zlibBound(data.length)];
 *     int size = ctx.zlibCompress(data, 0, data.length, out, 0, out.length);
 *
 *     byte[] back = new byte[data.length];          // the original length has to be stored by the caller
 *     ctx.zlibDecompress(out, 0, size, back, 0, back.length);
 * }
 * }</pre>
 */
public final class Deflate {
    /** Stores the data without compressing it. */
    public static final int MIN_LEVEL = 0;
    /** A good balance between speed and size. */
    public static final int DEFAULT_LEVEL = 6;
    /** The smallest output. Backends with a lower limit use their own, see {@link DeflateBackend#maxLevel()}. */
    public static final int MAX_LEVEL = 12;

    private Deflate() {
    }

    /** Holds the choice: class initialisation makes it happen once, whichever thread comes first. */
    private static final class Holder {
        static final NativeLoader.Choice CHOICE = NativeLoader.choose();
    }

    /**
     * The backend this process uses. The first call chooses it, which takes longer; call this at start-up if the first
     * request should not wait.
     *
     * @return always the same backend
     */
    public static DeflateBackend backend() {
        return Holder.CHOICE.backend();
    }

    /**
     * Creates a context on {@link #backend()}.
     *
     * @param level {@link #MIN_LEVEL} to {@link #MAX_LEVEL}
     * @return a new context; the caller closes it
     * @throws IllegalArgumentException if the level is out of range
     */
    public static DeflateContext createContext(int level) {
        return backend().createContext(level);
    }

    /**
     * How much space compressing {@code length} bytes to zlib can take at most. An output of this size always fits, at
     * every level and on every backend.
     *
     * @param length the size of the data to compress
     * @return the output size that is always enough
     * @throws IllegalArgumentException if {@code length} is negative, or so large that the result is no {@code int}
     */
    public static int zlibBound(int length) {
        if (length < 0) {
            throw new IllegalArgumentException("negative length: " + length);
        }
        long bound = zlibBoundOf(length);
        if (bound > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("too large for one buffer: " + length);
        }
        return (int) bound;
    }

    /**
     * Which backend was chosen, and why the others were not. Meant for the caller's log, since this library has none.
     *
     * @return the report
     */
    public static LoadReport loadReport() {
        return Holder.CHOICE.report();
    }

    /** libdeflate's worst case: 5 bytes for every stored block of at least 5,000 bytes, 2 bytes header, 4 bytes checksum. */
    static long zlibBoundOf(long length) {
        return length + 5L * Math.max((length + 4999L) / 5000, 1) + 6;
    }

    static int checkLevel(int level) {
        if (level < MIN_LEVEL || level > MAX_LEVEL) {
            throw new IllegalArgumentException("level " + level + " is not in " + MIN_LEVEL + " to " + MAX_LEVEL);
        }
        return level;
    }

    /** What happened when the backend was chosen. */
    public static final class LoadReport {
        private final String backend;
        private final String platform;
        private final Map<String, String> failures;

        LoadReport(String backend, String platform, Map<String, String> failures) {
            this.backend = backend;
            this.platform = platform;
            this.failures = Collections.unmodifiableMap(new LinkedHashMap<>(failures));
        }

        /**
         * The backend in use.
         *
         * @return {@code "ffm"}, {@code "jni"} or {@code "java"}
         */
        public String backend() {
            return this.backend;
        }

        /**
         * The system as the library sees it, or the bundled library in use.
         *
         * @return for example {@code "linux_x86_64"} or {@code "linux_x86_64_musl"}, or {@code "unsupported: "} with the system's own names
         */
        public String platform() {
            return this.platform;
        }

        /**
         * The backends that are not used although they would have been preferred, in that order. A setting that could not be followed is listed too.
         *
         * @return name to reason; empty if the first one worked. Cannot be changed
         */
        public Map<String, String> failures() {
            return this.failures;
        }

        /** Everything in one line, ready for a log. */
        @Override
        public String toString() {
            StringBuilder s = new StringBuilder("aegis-deflate: ").append(this.backend).append(" on ").append(this.platform);
            this.failures.forEach((name, why) -> s.append("; ").append(name).append(" not used: ").append(why));
            return s.toString();
        }
    }
}
