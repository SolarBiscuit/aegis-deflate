package io.github.solarbiscuit.aegis.deflate;

/** {@code java.util.zip}: works on every system. */
final class JavaBackend implements DeflateBackend {
    static final JavaBackend INSTANCE = new JavaBackend();
    private static final int MAX_LEVEL = 9;

    private JavaBackend() {
    }

    @Override
    public String name() {
        return "java.util.zip";
    }

    @Override
    public boolean isNative() {
        return false;
    }

    @Override
    public boolean supportsRawAddresses() {
        return false;
    }

    @Override
    public boolean prefersDirectBuffers() {
        return false;
    }

    @Override
    public int maxLevel() {
        return MAX_LEVEL;
    }

    @Override
    public DeflateContext createContext(int level) {
        return new JavaContext(Math.min(Deflate.checkLevel(level), MAX_LEVEL));
    }
}
