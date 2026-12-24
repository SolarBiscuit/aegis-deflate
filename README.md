# aegis-deflate

Fast zlib compression for Java 17, 21 and 25, built on [libdeflate](https://github.com/ebiggers/libdeflate).

> **In development. There is nothing to download yet.** The API exists and runs on `java.util.zip`; the native libraries come next. This page describes the goal.

## Goal

- **One small jar, no dependencies.** libdeflate for Linux (glibc and musl), Windows and macOS, on x86-64 and ARM64.
- **Works everywhere.** One native library per platform, called through JNI on Java 17 to 21 and through JNI or the Foreign Function & Memory API on Java 22
  and newer. Where native code cannot run, `java.util.zip` takes over.
- **One behaviour.** The same rules for sizes, errors and damaged data on every backend.
- **For whole buffers.** Native addresses, `ByteBuffer` and `byte[]`.

Not included, on purpose: encryption, streams, and pooling.

It is written for [Aegis](https://github.com/SolarBiscuit/Aegis), networking fixes for Minecraft servers, and meant for any Java program.

## Building

`./gradlew build`. Java 17 has to be installed, also if Gradle itself runs on a newer one. The jar ends up in `build/libs`.

## Licence

[MIT](LICENSE). libdeflate is also MIT, by Eric Biggers and Google LLC: [licence](licenses/LICENSE-libdeflate-MIT.txt).
