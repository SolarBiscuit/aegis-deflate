# aegis-deflate

[![CI](https://github.com/SolarBiscuit/aegis-deflate/actions/workflows/ci.yml/badge.svg)](https://github.com/SolarBiscuit/aegis-deflate/actions/workflows/ci.yml)

Fast zlib compression for Java 17, 21 and 25, built on [libdeflate](https://github.com/ebiggers/libdeflate).

> **In development. There is nothing to download yet.** The library works and is tested on all systems below, but its API can still change.

## Goal

- **One small jar, no dependencies.** libdeflate for Linux (glibc and musl), Windows and macOS, on x86-64 and ARM64.
- **Works everywhere.** One native library per platform, called through JNI, or through the Foreign Function & Memory API on Java 22 and newer if JNI
  fails. Where native code cannot run, `java.util.zip` takes over.
- **One behaviour.** The same rules for sizes, errors and damaged data on every backend.
- **For whole buffers.** Native addresses, `ByteBuffer` and `byte[]`.

Not included, on purpose: encryption, streams, and pooling.

It is written for [Aegis](https://github.com/SolarBiscuit/Aegis), networking fixes for Minecraft servers, and meant for any Java program.

## Tested systems

Every push runs all tests with Java 17, 21 and 25 on:

| | x86-64 | ARM64 |
|---|---|---|
| Linux (glibc 2.17 and newer) | Ubuntu 24.04 | Ubuntu 24.04 |
| Alpine Linux (musl) | yes | yes |
| Windows | Server 2025 | Windows 11 |
| macOS | 15 | 26 |

The native library alone is also tested on CentOS 7 and on an emulated x86-64 processor without AVX. The files are built for macOS 11 and newer, but older versions than the ones above
are not tested. So far, all of these systems compress the same data to the same bytes. That is not a promise.

## Speed

Against `java.util.zip`, on Minecraft chunk data (Ryzen 5 5600X, Linux, Java 25). Other systems have not been measured yet.

| Size | Compress, level 1 | Level 6 | Level 9 | Decompress |
|---|---|---|---|---|
| 256 bytes | 1.4x | 1.4x | 1.3x | 1.3x |
| 4 KiB | 2.7x | 3.2x | 4.5x | 2.2x |
| 64 KiB | 2.8x | 4.1x | 12x | 3.0x |
| 1 MiB | 2.8x | 4.0x | 12x | 3.2x |

The compressed size is about the same (within 1 % at level 6). With native addresses, a call creates no Java objects. Levels 10 to 12 compress a little better, but are slow and
take 8.6 MiB per context: use them for files, not for packets.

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

The same sources give the same files, byte for byte. With `--check` the script compares them with [native/natives.sha256](native/natives.sha256). The jar ends up in `build/libs`.

## Licence

[MIT](LICENSE). libdeflate is also MIT, by Eric Biggers and Google LLC: [licence](licenses/LICENSE-libdeflate-MIT.txt). The Windows libraries also
contain start-up code of MinGW-w64 ([licence](licenses/LICENSE-mingw-w64.txt)) and Zig's compiler runtime ([licence](licenses/LICENSE-Zig-MIT.txt)).
