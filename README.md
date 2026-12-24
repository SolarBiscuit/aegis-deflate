# aegis-deflate

Fast zlib compression for Java 17, 21 and 25, built on [libdeflate](https://github.com/ebiggers/libdeflate).

> **In development. There is nothing to download yet.** It works on Linux x86-64. The other systems are built but not tested yet. This page describes the goal.

## Goal

- **One small jar, no dependencies.** libdeflate for Linux (glibc and musl), Windows and macOS, on x86-64 and ARM64.
- **Works everywhere.** One native library per platform, called through JNI on Java 17 to 21 and through JNI or the Foreign Function & Memory API on Java 22
  and newer. Where native code cannot run, `java.util.zip` takes over.
- **One behaviour.** The same rules for sizes, errors and damaged data on every backend.
- **For whole buffers.** Native addresses, `ByteBuffer` and `byte[]`.

Not included, on purpose: encryption, streams, and pooling.

It is written for [Aegis](https://github.com/SolarBiscuit/Aegis), networking fixes for Minecraft servers, and meant for any Java program.

## Native access

- The library is copied from the jar to the user's cache folder (`~/.cache/aegis-deflate`, `%LOCALAPPDATA%\aegis-deflate` or `~/Library/Caches/aegis-deflate`) and loaded from there.
- Java 24 and newer print a warning when a library uses native code. `--enable-native-access=ALL-UNNAMED` turns it off.
- `Deflate.loadReport()` says in one line what is in use, and why something better is not.

| System property | Meaning |
|---|---|
| `aegis.deflate.backend` | `ffm`, `jni` or `java`: use only this one, or Java if it does not work |
| `aegis.deflate.dir` | Folder for the native library. Nobody else may be able to write to it |
| `aegis.deflate.library` | A library file to use instead of the bundled one |

## Building

`./gradlew build`. Java 17 has to be installed, also if Gradle itself runs on a newer one.

The native libraries for all platforms are built on any one computer, with Python 3, a JDK and [Zig 0.17.1](https://ziglang.org/download/):

```
python3 native/build.py --zig <path of zig> --java-home <path of a JDK>
```

The same sources give the same files, byte for byte; `build/natives/natives.sha256` has the hashes. The jar ends up in `build/libs`.

## Licence

[MIT](LICENSE). libdeflate is also MIT, by Eric Biggers and Google LLC: [licence](licenses/LICENSE-libdeflate-MIT.txt). The Windows libraries also
contain start-up code of MinGW-w64 ([licence](licenses/LICENSE-mingw-w64.txt)) and Zig's compiler runtime ([licence](licenses/LICENSE-Zig-MIT.txt)).
