package io.github.solarbiscuit.aegis.deflate;

import java.security.MessageDigest;
import java.util.HexFormat;

/** Prints one hash over what the backend in use makes of the same data at every level. Systems with the same hash compress to the same bytes; nobody promises that they do. */
public final class OutputHash {
    private OutputHash() {
    }

    public static void main(String[] args) throws Exception {
        if (!Deflate.backend().isNative()) {
            throw new IllegalStateException(Deflate.loadReport().toString());
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (int level = Deflate.MIN_LEVEL; level <= Deflate.MAX_LEVEL; level++) {
            try (DeflateContext ctx = Deflate.createContext(level)) {
                for (int length : new int[] {0, 1, 100, 256, 1000, 5000, 16384, 65536, 300_000, 1 << 20}) {
                    for (byte[] data : new byte[][] {TestData.text(length), TestData.random(length)}) {
                        byte[] packed = new byte[Deflate.zlibBound(length)];
                        digest.update(packed, 0, ctx.zlibCompress(data, 0, length, packed, 0, packed.length));
                    }
                }
            }
        }
        System.out.println("output " + HexFormat.of().formatHex(digest.digest()));
    }
}
