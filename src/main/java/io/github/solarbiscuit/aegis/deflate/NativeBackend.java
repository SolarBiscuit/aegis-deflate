package io.github.solarbiscuit.aegis.deflate;

import java.util.Locale;

/** libdeflate, through JNI or the Foreign Function &amp; Memory API. */
final class NativeBackend implements DeflateBackend {
    static final String LIBDEFLATE = "1.27";

    private final NativeCalls calls;

    NativeBackend(NativeCalls calls) {
        this.calls = calls;
    }

    /** For the tests. */
    NativeCalls calls() {
        return this.calls;
    }

    @Override
    public String name() {
        return "libdeflate " + LIBDEFLATE + " (" + this.calls.kind().toUpperCase(Locale.ROOT) + ")";
    }

    @Override
    public boolean isNative() {
        return true;
    }

    @Override
    public boolean supportsRawAddresses() {
        return true;
    }

    @Override
    public boolean prefersDirectBuffers() {
        return true;
    }

    @Override
    public int maxLevel() {
        return Deflate.MAX_LEVEL;
    }

    @Override
    public DeflateContext createContext(int level) {
        return new NativeContext(Deflate.checkLevel(level), this.calls);
    }
}
