# Changelog

Newest first. Versions follow [semantic versioning](https://semver.org); before 1.0.0 a minor version may change the API, and says so here.

## Unreleased

- The public API: `Deflate`, `DeflateBackend`, `DeflateContext`, `NativeCounters`.
- A backend on `java.util.zip` that works on every system.
- The native library for eight platforms, built from libdeflate 1.27 by `native/build.py`.
- Java uses it: through JNI from Java 17 on, through the Foreign Function & Memory API from Java 22 on. Where neither works, `java.util.zip` takes over and
  `Deflate.loadReport()` says why.
- Settings: `aegis.deflate.backend`, `aegis.deflate.dir`, `aegis.deflate.library`.
