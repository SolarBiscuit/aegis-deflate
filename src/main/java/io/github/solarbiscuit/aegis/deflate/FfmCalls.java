package io.github.solarbiscuit.aegis.deflate;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Optional;

/**
 * The Foreign Function &amp; Memory API of Java 22 and newer, from Java 17 bytecode: {@code java.lang.foreign} is only touched by reflection
 * while loading. The finished method handles take and return types that Java 17 knows.
 */
final class FfmCalls extends NativeCalls {
    /** Found by {@link #open}, then taken over by {@link Handles}. */
    private static MethodHandle[] opened;

    /** The handles as constants, which is what lets the JIT compile a call straight into the caller. */
    private static final class Handles {
        static final MethodHandle ABI = opened[0];
        static final MethodHandle NEW_COMPRESSOR = opened[1];
        static final MethodHandle NEW_DECOMPRESSOR = opened[2];
        static final MethodHandle FREE_COMPRESSOR = opened[3];
        static final MethodHandle FREE_DECOMPRESSOR = opened[4];
        static final MethodHandle COMPRESS = opened[5];
        static final MethodHandle DECOMPRESS = opened[6];
        static final MethodHandle COMPRESS_BUFFERS = opened[7];
        static final MethodHandle DECOMPRESS_BUFFERS = opened[8];
    }

    private FfmCalls() {
    }

    /**
     * Loads the library. The first one that has all functions stays for the life of the process, as with JNI.
     *
     * @throws Throwable whatever the API throws; {@code IllegalCallerException} if this program may not use native code
     */
    static synchronized FfmCalls open(Path library) throws Throwable {
        if (opened == null) {
            opened = new Linking(library).all();
        }
        return new FfmCalls();
    }

    /** The reflection part. */
    private static final class Linking {
        private final Object lookup;
        private final Object linker = call(type("Linker"), "nativeLinker", null);
        private final Class<?> segment = type("MemorySegment");
        private final Class<?> layout = type("MemoryLayout");
        private final Object jint = type("ValueLayout").getField("JAVA_INT").get(null);
        private final Object jlong = type("ValueLayout").getField("JAVA_LONG").get(null);
        private final Object address = type("ValueLayout").getField("ADDRESS").get(null);

        Linking(Path library) throws Throwable {
            Object forever = call(type("Arena"), "global", null);
            this.lookup = call(type("SymbolLookup"), "libraryLookup", null, new Class<?>[] {Path.class, type("Arena")}, library, forever);
        }

        MethodHandle[] all() throws Throwable {
            return new MethodHandle[] {
                    link("aegis_deflate_abi", this.jint),
                    link("aegis_deflate_new_compressor", this.jlong, this.jint),
                    link("aegis_deflate_new_decompressor", this.jlong),
                    link("aegis_deflate_free_compressor", null, this.jlong),
                    link("aegis_deflate_free_decompressor", null, this.jlong),
                    // Addresses as 64-bit integers: every calling convention we support passes both the same way.
                    link("aegis_deflate_zlib_compress", this.jlong, this.jlong, this.jlong, this.jlong, this.jlong, this.jlong),
                    link("aegis_deflate_zlib_decompress", this.jlong, this.jlong, this.jlong, this.jlong, this.jlong, this.jlong),
                    buffers("aegis_deflate_zlib_compress"),
                    buffers("aegis_deflate_zlib_decompress"),
            };
        }

        /**
         * Takes the buffers themselves: {@code (long, Buffer, long, Buffer, long)long}. The linker then sees their memory segments and keeps
         * another thread from freeing the memory during the call, which it cannot do for a plain address.
         */
        private MethodHandle buffers(String name) throws Throwable {
            MethodHandle ofBuffer = MethodHandles.publicLookup().findStatic(this.segment, "ofBuffer", MethodType.methodType(this.segment, Buffer.class));
            MethodHandle call = link(name, this.jlong, this.jlong, this.address, this.jlong, this.address, this.jlong);
            return MethodHandles.filterArguments(MethodHandles.filterArguments(call, 1, ofBuffer), 3, ofBuffer);
        }

        private MethodHandle link(String name, Object result, Object... arguments) throws Throwable {
            Object symbol = ((Optional<?>) call(type("SymbolLookup"), "find", this.lookup, new Class<?>[] {String.class}, name))
                    .orElseThrow(() -> new UnsatisfiedLinkError("the library has no " + name));
            Object layouts = Array.newInstance(this.layout, arguments.length);
            System.arraycopy(arguments, 0, layouts, 0, arguments.length);
            Class<?> descriptor = type("FunctionDescriptor");
            Object signature = result == null
                    ? call(descriptor, "ofVoid", null, new Class<?>[] {layouts.getClass()}, layouts)
                    : call(descriptor, "of", null, new Class<?>[] {this.layout, layouts.getClass()}, result, layouts);
            Object noOptions = Array.newInstance(type("Linker$Option"), 0);
            return (MethodHandle) call(type("Linker"), "downcallHandle", this.linker, new Class<?>[] {this.segment, descriptor, noOptions.getClass()},
                    symbol, signature, noOptions);
        }

        private static Class<?> type(String name) throws ClassNotFoundException {
            return Class.forName("java.lang.foreign." + name);
        }

        private static Object call(Class<?> type, String name, Object on) throws Throwable {
            return call(type, name, on, new Class<?>[0]);
        }

        private static Object call(Class<?> type, String name, Object on, Class<?>[] parameters, Object... arguments) throws Throwable {
            try {
                return type.getMethod(name, parameters).invoke(on, arguments);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /** The C functions throw nothing. What arrives here comes from Java, for example because a buffer's memory was already freed. */
    private static RuntimeException unchecked(Throwable t) {
        if (t instanceof Error e) {
            throw e;
        }
        return t instanceof RuntimeException e ? e : new IllegalStateException(t);
    }

    @Override
    String kind() {
        return "ffm";
    }

    @Override
    int abi() {
        try {
            return (int) Handles.ABI.invokeExact();
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    long newCompressor(int level) {
        try {
            return (long) Handles.NEW_COMPRESSOR.invokeExact(level);
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    long newDecompressor() {
        try {
            return (long) Handles.NEW_DECOMPRESSOR.invokeExact();
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    void freeCompressor(long compressor) {
        try {
            Handles.FREE_COMPRESSOR.invokeExact(compressor);
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    void freeDecompressor(long decompressor) {
        try {
            Handles.FREE_DECOMPRESSOR.invokeExact(decompressor);
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    long compress(long compressor, long in, long inLength, long out, long capacity) {
        try {
            return (long) Handles.COMPRESS.invokeExact(compressor, in, inLength, out, capacity);
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    long decompress(long decompressor, long in, long inLength, long out, long expected) {
        try {
            return (long) Handles.DECOMPRESS.invokeExact(decompressor, in, inLength, out, expected);
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    long compress(long compressor, ByteBuffer in, ByteBuffer out) {
        try {
            return (long) Handles.COMPRESS_BUFFERS.invokeExact(compressor, (Buffer) in, (long) in.remaining(), (Buffer) out, (long) out.remaining());
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }

    @Override
    long decompress(long decompressor, ByteBuffer in, ByteBuffer out) {
        try {
            return (long) Handles.DECOMPRESS_BUFFERS.invokeExact(decompressor, (Buffer) in, (long) in.remaining(), (Buffer) out, (long) out.remaining());
        } catch (Throwable t) {
            throw unchecked(t);
        }
    }
}
