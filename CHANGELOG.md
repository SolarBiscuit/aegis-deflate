# Changelog

Newest first. Versions follow [semantic versioning](https://semver.org); before 1.0.0 a minor version may change the API, and says so here.

## Unreleased

- The public API: `Deflate`, `DeflateBackend`, `DeflateContext`, `NativeCounters`.
- A backend on `java.util.zip` that works on every system.
- The native library for eight platforms, built from libdeflate 1.27 by `native/build.py`.
- Java uses it through JNI, or on Java 22 and newer through the Foreign Function & Memory API if JNI fails. Where neither works, `java.util.zip` takes over and
  `Deflate.loadReport()` says why.
- About 3 to 4 times as fast as `java.util.zip` at level 6 for data from 4 KiB up, 1.3 times at 256 bytes (Ryzen 5 5600X, Minecraft chunk data).
- `native/natives.sha256` lists the hashes of the native files, and `native/build.py --check` compares.
- Tested by CI on Linux, Alpine, Windows and macOS, on x86-64 and ARM64.
- Settings: `aegis.deflate.backend`, `aegis.deflate.dir`, `aegis.deflate.library`.
