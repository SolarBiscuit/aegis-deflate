package io.github.solarbiscuit.aegis.deflate;

/** An implementation and what it can do. Safe to use from any thread. */
public sealed interface DeflateBackend permits JavaBackend, NativeBackend {
    /**
     * A name for people.
     *
     * @return for example {@code "libdeflate 1.27 (JNI)"} or {@code "java.util.zip"}
     */
    String name();

    /**
     * Whether this is libdeflate rather than the JDK's own zlib.
     *
     * @return true for the native backends
     */
    boolean isNative();

    /**
     * Whether contexts accept raw addresses.
     *
     * @return false means that {@link DeflateContext#zlibCompressAddress} and
     *         {@link DeflateContext#zlibDecompressAddress} always throw
     */
    boolean supportsRawAddresses();

    /**
     * Whether direct buffers save a copy.
     *
     * @return true if direct buffers are the faster choice
     */
    boolean prefersDirectBuffers();

    /**
     * The highest level that makes a difference. Higher levels are accepted and treated as this one.
     *
     * @return 12 for libdeflate, 9 for {@code java.util.zip}
     */
    int maxLevel();

    /**
     * Creates a context.
     *
     * @param level {@link Deflate#MIN_LEVEL} to {@link Deflate#MAX_LEVEL}
     * @return a new context; the caller closes it
     * @throws IllegalArgumentException if the level is out of range
     */
    DeflateContext createContext(int level);
}
