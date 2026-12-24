package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

/** The self-test has to notice a library that loads but does not work. */
class SelfTestTest {
    /** The real library with one fault. */
    private static class Faulty extends NativeCalls {
        private final NativeCalls real;

        Faulty() {
            assumeTrue(NativeLoader.choose("jni").backend() instanceof NativeBackend);
            this.real = ((NativeBackend) NativeLoader.choose("jni").backend()).calls();
        }

        @Override
        String kind() {
            return this.real.kind();
        }

        @Override
        int abi() {
            return this.real.abi();
        }

        @Override
        long newCompressor(int level) {
            return this.real.newCompressor(level);
        }

        @Override
        long newDecompressor() {
            return this.real.newDecompressor();
        }

        @Override
        void freeCompressor(long compressor) {
            this.real.freeCompressor(compressor);
        }

        @Override
        void freeDecompressor(long decompressor) {
            this.real.freeDecompressor(decompressor);
        }

        @Override
        long compress(long compressor, long in, long inLength, long out, long capacity) {
            return this.real.compress(compressor, in, inLength, out, capacity);
        }

        @Override
        long decompress(long decompressor, long in, long inLength, long out, long expected) {
            return this.real.decompress(decompressor, in, inLength, out, expected);
        }

        @Override
        long compress(long compressor, ByteBuffer in, ByteBuffer out) {
            return this.real.compress(compressor, in, out);
        }

        @Override
        long decompress(long decompressor, ByteBuffer in, ByteBuffer out) {
            return this.real.decompress(decompressor, in, out);
        }
    }

    private static void refused(NativeCalls faulty, String why) {
        String message = assertThrows(IllegalStateException.class, () -> SelfTest.run(faulty)).getMessage();
        assertTrue(message.contains(why), message);
    }

    @Test
    void acceptsTheRealLibrary() {
        NativeCalls real = new Faulty(); // outside: it skips the test where native code is not allowed
        assertDoesNotThrow(() -> SelfTest.run(real));
    }

    @Test
    void refusesAnotherVersion() {
        refused(new Faulty() {
            @Override
            int abi() {
                return ABI + 1;
            }
        }, "another version");
    }

    @Test
    void refusesWrongOutput() {
        refused(new Faulty() {
            @Override
            long decompress(long decompressor, ByteBuffer in, ByteBuffer out) {
                long used = super.decompress(decompressor, in, out);
                out.put(out.limit() - 1, (byte) 0);
                return used;
            }
        }, "known stream");
    }

    @Test
    void refusesALibraryThatAcceptsDamagedData() {
        refused(new Faulty() {
            @Override
            long decompress(long decompressor, ByteBuffer in, ByteBuffer out) {
                return Math.abs(super.decompress(decompressor, in, out));
            }
        }, "wrong checksum");
    }

    @Test
    void refusesALibraryThatDoesNotCompress() {
        refused(new Faulty() {
            @Override
            long compress(long compressor, ByteBuffer in, ByteBuffer out) {
                return 0;
            }
        }, "cannot compress");
    }

    @Test
    void refusesALibraryThatLosesData() {
        refused(new Faulty() {
            @Override
            long compress(long compressor, ByteBuffer in, ByteBuffer out) {
                in.put(100, (byte) ~in.get(100)); // what is compressed is not what was given
                long size = super.compress(compressor, in, out);
                in.put(100, (byte) ~in.get(100));
                return size;
            }
        }, "does not give back");
    }
}
