# Changelog

Newest first. Versions follow [semantic versioning](https://semver.org); before 1.0.0 a minor version may change the API, and says so here.

## Unreleased

- The public API: `Deflate`, `DeflateBackend`, `DeflateContext`, `NativeCounters`.
- A backend on `java.util.zip` that works on every system. It is not faster than Java itself.
- The native library for eight platforms, built from libdeflate 1.27 by `native/build.py`. Java does not use it yet.
