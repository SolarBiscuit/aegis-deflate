# Third-party sources

`libdeflate/` holds the library sources of [libdeflate 1.27](https://github.com/ebiggers/libdeflate/releases/tag/v1.27), unchanged: `lib/`, `libdeflate.h`,
`common_defs.h` and the licence (`COPYING`, MIT). Its programs, tests and build files are left out.

- Commit `d168ceba9e89e6db03f463dfb0b05e1cf5dd2cf3`
- `libdeflate-1.27.tar.gz`, SHA-256 `fd87458fadf2cbac51d66762c81f41ed7c7a2bb42047f3c4e6cb74675bae9c72`

`libdeflate/SHA256SUMS` lists every file. `native/build.py` refuses to build if a file differs, is missing or was added.

For x86-64, the build compiles a copy in which one condition of `lib/hc_matchfinder.h` is wrapped in libdeflate's own `unlikely()`. That is a hint for the compiler: levels
8 and 9 get faster, and the compressed bytes stay the same. The change is `HINT_AFTER` in `build.py`.
