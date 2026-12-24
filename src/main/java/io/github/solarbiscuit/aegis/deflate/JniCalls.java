package io.github.solarbiscuit.aegis.deflate;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.file.Path;

/** JNI. The names and types of the native methods are part of the C layer. */
final class JniCalls extends NativeCalls {
    private JniCalls() {
    }

    /**
     * Loads the library. Java binds the native methods to the first one that has them, so a second library cannot replace one that
     * loaded but failed its self-test.
     *
     * @throws UnsatisfiedLinkError if the system cannot load it, or another class loader already has this file
     */
    @SuppressWarnings("restricted") // Java 24 and newer warn about System.load
    static JniCalls open(Path library) {
        System.load(library.toString());
        return new JniCalls();
    }

    private static native int abi0();

    private static native long newCompressor0(int level);

    private static native long newDecompressor0();

    private static native void freeCompressor0(long compressor);

    private static native void freeDecompressor0(long decompressor);

    private static native long compress0(long compressor, long in, long inLength, long out, long capacity);

    private static native long decompress0(long decompressor, long in, long inLength, long out, long expected);

    private static native long compressBuffers0(long compressor, Buffer in, long inOffset, long inLength, Buffer out, long outOffset, long capacity);

    private static native long decompressBuffers0(long decompressor, Buffer in, long inOffset, long inLength, Buffer out, long outOffset, long expected);

    @Override
    String kind() {
        return "jni";
    }

    @Override
    int abi() {
        return abi0();
    }

    @Override
    long newCompressor(int level) {
        return newCompressor0(level);
    }

    @Override
    long newDecompressor() {
        return newDecompressor0();
    }

    @Override
    void freeCompressor(long compressor) {
        freeCompressor0(compressor);
    }

    @Override
    void freeDecompressor(long decompressor) {
        freeDecompressor0(decompressor);
    }

    @Override
    long compress(long compressor, long in, long inLength, long out, long capacity) {
        return compress0(compressor, in, inLength, out, capacity);
    }

    @Override
    long decompress(long decompressor, long in, long inLength, long out, long expected) {
        return decompress0(decompressor, in, inLength, out, expected);
    }

    /**
     * Java checks every access to a buffer, native code does not. Since Java 22 a buffer's memory can be freed by closing its arena: reading one byte here makes
     * that an IllegalStateException instead of a crash.
     */
    private static void checkAlive(ByteBuffer buffer) {
        if (buffer.hasRemaining()) {
            buffer.get(buffer.position());
        }
    }

    @Override
    long compress(long compressor, ByteBuffer in, ByteBuffer out) {
        checkAlive(in);
        checkAlive(out);
        return compressBuffers0(compressor, in, in.position(), in.remaining(), out, out.position(), out.remaining());
    }

    @Override
    long decompress(long decompressor, ByteBuffer in, ByteBuffer out) {
        checkAlive(in);
        checkAlive(out);
        return decompressBuffers0(decompressor, in, in.position(), in.remaining(), out, out.position(), out.remaining());
    }
}
