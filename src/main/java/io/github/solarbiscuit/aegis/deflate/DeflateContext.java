package io.github.solarbiscuit.aegis.deflate;

import java.nio.ByteBuffer;
import java.util.zip.DataFormatException;

/**
 * Compresses and decompresses whole buffers in zlib format. Holds memory outside the Java heap until it is closed, so
 * keep one and use it again instead of creating one per call.
 *
 * <p><b>Not thread-safe.</b> A context may move from one thread to another, but only one thread may use it at a time,
 * and {@link #close()} counts as use. Breaking this rule can corrupt data or crash the process.
 *
 * <p>All backends follow the same rules:
 * <ul>
 * <li>Compressing returns 0 if the output does not fit. An output of {@link Deflate#zlibBound} always fits.</li>
 * <li>Decompressing must give exactly the expected number of bytes. Fewer or more is a {@link DataFormatException}, and
 * nothing is ever written behind the expected length.</li>
 * <li>Decompressing returns how many compressed bytes the stream took. Bytes after the stream are not an error. A caller
 * that does not want them compares the result with the source length.</li>
 * <li>Damaged streams and streams that ask for a preset dictionary are a {@code DataFormatException}. Native backends
 * accept codes that the DEFLATE standard reserves if the checksum matches; {@code java.util.zip} does not. Running out of
 * memory is an {@link OutOfMemoryError}, never a {@code DataFormatException}.</li>
 * <li>After a 0 or an exception the bytes in the output are undefined.</li>
 * <li>Source and output must not overlap.</li>
 * </ul>
 *
 * <p>The compressed bytes themselves are not part of the contract. They differ between backends and versions.
 *
 * <p><b>Sizes from outside:</b> if the expected length comes from a network or a file, limit it before allocating the
 * output. A few bytes can claim to be gigabytes.
 */
public sealed interface DeflateContext extends AutoCloseable permits AbstractContext {
    /**
     * The level in use.
     *
     * @return the level asked for, or {@link DeflateBackend#maxLevel()} if that is lower
     */
    int level();

    /**
     * Compresses memory given by address. The caller guarantees that both ranges are valid and stay so during the call.
     *
     * @param src address of the data
     * @param srcLength size of the data
     * @param dst address of the output
     * @param dstCapacity space in the output
     * @return the compressed size, or 0 if it does not fit
     * @throws UnsupportedOperationException if {@link DeflateBackend#supportsRawAddresses()} is false
     * @throws IllegalArgumentException if a length is negative, or an address is 0 and its length is not
     * @throws IllegalStateException if the context is closed
     */
    int zlibCompressAddress(long src, int srcLength, long dst, int dstCapacity);

    /**
     * Decompresses memory given by address. The caller guarantees that both ranges are valid and stay so during the call.
     *
     * @param src address of the zlib stream
     * @param srcLength bytes available there; may be more than the stream
     * @param dst address of the output
     * @param expectedLength the exact decompressed size
     * @return how many bytes of the source the stream took
     * @throws DataFormatException if the stream is damaged or has another size
     * @throws UnsupportedOperationException if {@link DeflateBackend#supportsRawAddresses()} is false
     * @throws IllegalArgumentException if a length is negative, or an address is 0 and its length is not
     * @throws IllegalStateException if the context is closed
     */
    int zlibDecompressAddress(long src, int srcLength, long dst, int expectedLength) throws DataFormatException;

    /**
     * Compresses everything between the source's position and limit into the output's remaining space. Any mix of direct
     * and heap buffers works. On success both positions move behind what was read and written; otherwise neither moves.
     *
     * @param src the data
     * @param dst the output
     * @return the compressed size, or 0 if it does not fit
     * @throws java.nio.ReadOnlyBufferException if the output is read-only
     * @throws IllegalArgumentException if both are the same buffer
     * @throws IllegalStateException if the context is closed
     */
    int zlibCompress(ByteBuffer src, ByteBuffer dst);

    /**
     * Decompresses the zlib stream at the source's position. Any mix of direct and heap buffers works. On success the
     * source's position moves behind the stream and the output's behind the decompressed bytes; after an exception
     * neither has moved.
     *
     * @param src the zlib stream; more bytes may follow it
     * @param dst the output
     * @param expectedLength the exact decompressed size
     * @return how many bytes of the source the stream took
     * @throws DataFormatException if the stream is damaged or has another size
     * @throws java.nio.ReadOnlyBufferException if the output is read-only
     * @throws IllegalArgumentException if {@code expectedLength} is negative or larger than the output's remaining space,
     *         or both are the same buffer
     * @throws IllegalStateException if the context is closed
     */
    int zlibDecompress(ByteBuffer src, ByteBuffer dst, int expectedLength) throws DataFormatException;

    /**
     * Compresses a part of an array.
     *
     * @param src the data
     * @param srcOffset where it starts
     * @param srcLength its size
     * @param dst the output
     * @param dstOffset where to write
     * @param dstCapacity how much may be written
     * @return the compressed size, or 0 if it does not fit
     * @throws IndexOutOfBoundsException if a range is not inside its array
     * @throws IllegalStateException if the context is closed
     */
    int zlibCompress(byte[] src, int srcOffset, int srcLength, byte[] dst, int dstOffset, int dstCapacity);

    /**
     * Decompresses a zlib stream from an array.
     *
     * @param src holds the zlib stream
     * @param srcOffset where it starts
     * @param srcLength bytes available; may be more than the stream
     * @param dst the output
     * @param dstOffset where to write
     * @param expectedLength the exact decompressed size
     * @return how many bytes of the source the stream took
     * @throws DataFormatException if the stream is damaged or has another size
     * @throws IndexOutOfBoundsException if a range is not inside its array
     * @throws IllegalStateException if the context is closed
     */
    int zlibDecompress(byte[] src, int srcOffset, int srcLength, byte[] dst, int dstOffset, int expectedLength)
            throws DataFormatException;

    /** Frees the context's memory. Closing again does nothing. */
    @Override
    void close();
}
