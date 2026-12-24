#!/usr/bin/env python3
"""Builds the native library for every platform, on any one computer.

    python3 native/build.py [--zig PATH] [--java-home DIR] [--out DIR] [platform ...]

Needs Zig 0.17.1 (https://ziglang.org/download) and any JDK, for jni.h. Writes build/natives/<platform>/<library> and build/natives/natives.sha256.
Stops if a libdeflate source file is not the original, or if a finished library exports or needs anything that is not listed here.
"""
import argparse
import concurrent.futures
import hashlib
import os
import pathlib
import shutil
import subprocess
import sys

import inspect_library

ZIG_VERSION = "0.17.1"
NATIVE = pathlib.Path(__file__).resolve().parent
LIBDEFLATE = NATIVE / "third_party" / "libdeflate"
SOURCES = [NATIVE / "src" / "aegis_deflate.c"] + [LIBDEFLATE / "lib" / name for name in (
    "adler32.c", "arm/cpu_features.c", "deflate_compress.c", "deflate_decompress.c", "utils.c", "x86/cpu_features.c", "zlib_compress.c",
    "zlib_decompress.c")]
# libdeflate marks its functions as exported. This empties the mark, so that -fvisibility=hidden decides, without changing its sources.
# Our own files write __visibility__, which stays as it is.
VISIBILITY = "-Dvisibility(x)="
GLIBC = "2.17"  # nothing newer is used; CentOS 7 and later

# Zig's macOS linker exports these two itself. Harmless: macOS looks symbols up per library.
ZIG_MACOS = {"__dso_handle", "_mh_dylib_header"}

# platform: Zig target, file name
PLATFORMS = {
    "linux_x86_64": ("x86_64-linux-gnu." + GLIBC, "libaegis_deflate.so"),
    "linux_aarch64": ("aarch64-linux-gnu." + GLIBC, "libaegis_deflate.so"),
    "linux_x86_64_musl": ("x86_64-linux-musl", "libaegis_deflate.so"),
    "linux_aarch64_musl": ("aarch64-linux-musl", "libaegis_deflate.so"),
    "windows_x86_64": ("x86_64-windows-gnu", "aegis_deflate.dll"),
    "windows_aarch64": ("aarch64-windows-gnu", "aegis_deflate.dll"),
    "macos_x86_64": ("x86_64-macos.11.0", "libaegis_deflate.dylib"),
    "macos_aarch64": ("aarch64-macos.11.0", "libaegis_deflate.dylib"),
}


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_sources():
    listed = {}
    for line in (LIBDEFLATE / "SHA256SUMS").read_text().splitlines():
        digest, name = line.split("  ", 1)
        listed[name] = digest
    found = {p.relative_to(LIBDEFLATE).as_posix(): sha256(p) for p in LIBDEFLATE.rglob("*") if p.is_file() and p.name != "SHA256SUMS"}
    wrong = sorted(name for name in listed.keys() | found.keys() if listed.get(name) != found.get(name))
    if wrong:
        sys.exit("FAIL not the original libdeflate sources: " + ", ".join(wrong))


def link_flags(platform, exports, work):
    if platform.startswith("linux"):
        script = work / "exports.map"
        script.write_text("{ global: %s local: *; };\n" % "".join(name + "; " for name in exports))
        # -Bsymbolic: another libdeflate in the process can neither replace ours nor be replaced by it
        return ["-Wl,--version-script=%s" % script, "-Wl,-Bsymbolic", "-Wl,-soname,libaegis_deflate.so", "-Wl,-z,relro,-z,now", "-Wl,--gc-sections"]
    if platform.startswith("macos"):  # Zig ignores -exported_symbols_list without a word; VISIBILITY does the work
        return ["-Wl,-install_name,@rpath/libaegis_deflate.dylib", "-Wl,-dead_strip"]
    return []  # Windows exports only what the source marks


def too_new(command, platform):
    """CPU features that these compiler flags allow everywhere, beyond what every CPU of the platform has. libdeflate's own checks at run time do not count."""
    macros = subprocess.run([str(part) for part in command] + ["-dM", "-E", "-x", "c", os.devnull], capture_output=True, text=True).stdout.split()
    if "__SIZEOF_POINTER__" not in macros:
        return ["unknown, the compiler does not say"]
    if platform.startswith("macos"):  # every Mac with macOS 11 has these
        features = {"__AVX__", "__AVX2__", "__BMI__", "__BMI2__", "__LZCNT__"} if platform.endswith("x86_64") else set()
    else:
        features = {"__SSE3__", "__SSSE3__", "__SSE4_1__", "__SSE4_2__", "__POPCNT__", "__AVX__", "__AVX2__", "__BMI__", "__BMI2__", "__LZCNT__", "__ARM_FEATURE_CRC32",
                    "__ARM_FEATURE_DOTPROD", "__ARM_FEATURE_ATOMICS", "__ARM_FEATURE_CRYPTO", "__ARM_FEATURE_SVE"}
    return sorted(features & set(macros))


def build(platform, zig, jni, out, exports):
    target, name = PLATFORMS[platform]
    folder = out / platform
    work = out / ".work" / platform
    for path in (folder, work):
        shutil.rmtree(path, ignore_errors=True)
        path.mkdir(parents=True)
    command = [zig, "cc", "-target", target, "-mcpu=baseline", "-shared", "-fPIC", "-std=gnu11", "-O2", "-DNDEBUG", "-g0", "-s",
               "-fvisibility=hidden", VISIBILITY, "-fno-sanitize=undefined", "-ffunction-sections", "-fdata-sections", "-Wall", "-Werror",
               "-I", NATIVE / "src", "-isystem", jni, "-I", LIBDEFLATE]
    if platform.startswith("macos"):
        command.append("-mno-outline")  # as upstream: outlining slows the compressor down
    else:
        # Zig keeps frame pointers and unrolls loops, gcc's -O2 does neither. Without these two, compressing 16 KiB and more takes up to 9 % longer
        # than with gcc (measured on x86-64). Apple's ABI wants the frame pointers.
        command += ["-fomit-frame-pointer", "-fno-unroll-loops"]
    if platform.endswith("x86_64") or platform.endswith("x86_64_musl"):
        # Better order and choice of instructions for CPUs of the last ten years, without using newer ones; what comes out still runs on every x86-64 CPU.
        # Without these two, level 6 takes up to 5 % longer and level 9 up to 20 % (Bench/native/yardstick.sh). Not measured on ARM, so not used there.
        # Do not write -mtune=haswell: Zig takes that for -mcpu, and the library would crash on older CPUs. too_new() watches over it.
        command += ["-Xclang", "-tune-cpu", "-Xclang", "haswell", "-mllvm", "-disable-lsr"]
    if platform.startswith("windows"):
        command.remove("-fPIC")  # always the case there
    newer = too_new(command, platform)
    if newer:
        return platform, None, "would need a newer CPU: " + ", ".join(newer)
    command += link_flags(platform, exports, work) + SOURCES + ["-o", folder / name]
    done = subprocess.run([str(part) for part in command], capture_output=True, text=True)
    if done.returncode or not (folder / name).is_file():
        return platform, None, "does not build:\n" + (done.stderr or done.stdout)
    for extra in folder.iterdir():
        if extra.name != name:
            extra.unlink()  # import library and debug file on Windows
    return platform, folder / name, done.stderr.strip()


def problems(platform, path, exports):
    """Everything about a finished library that is not as planned."""
    seen = inspect_library.read(path)
    bad = []
    expected = set(exports) | (ZIG_MACOS if platform.startswith("macos") else set())
    if seen["exports"] != expected:
        bad.append("exports differ: %s" % ", ".join(sorted(seen["exports"] ^ expected)))
    if platform.endswith("musl"):
        allowed = seen["needs"] <= {"libc.so", "libc.musl-x86_64.so.1", "libc.musl-aarch64.so.1"}
    elif platform.startswith("linux"):
        allowed = seen["needs"] <= {"libc.so.6"}
        newest = tuple(int(n) for n in GLIBC.split("."))
        for version in seen["versions"]:
            if tuple(int(n) for n in version.replace("GLIBC_", "").split(".")) > newest:
                bad.append("needs " + version)
    elif platform.startswith("windows"):
        allowed = all(n.lower() == "kernel32.dll" or n.lower().startswith("api-ms-win-crt-") for n in seen["needs"])
    else:
        allowed = seen["needs"] <= {"/usr/lib/libSystem.B.dylib"}
        if "macOS 11.0" not in seen["versions"]:
            bad.append("built for %s" % ", ".join(seen["versions"]))
        if platform == "macos_aarch64" and "signed" not in seen["versions"]:
            bad.append("not signed; ARM Macs refuse such files")
    if not allowed:
        bad.append("needs %s" % ", ".join(sorted(seen["needs"])))
    return bad, seen


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("platforms", nargs="*", metavar="platform", help="default: all of " + ", ".join(PLATFORMS))
    parser.add_argument("--zig", default=os.environ.get("ZIG") or shutil.which("zig"))
    parser.add_argument("--java-home", default=os.environ.get("JAVA_HOME"))
    parser.add_argument("--out", type=pathlib.Path, default=NATIVE.parent / "build" / "natives")
    args = parser.parse_args()
    unknown = [p for p in args.platforms if p not in PLATFORMS]
    if unknown:
        parser.error("unknown platform: " + ", ".join(unknown))
    if not args.zig:
        parser.error("Zig not found: use --zig or set ZIG")
    version = subprocess.run([args.zig, "version"], capture_output=True, text=True).stdout.strip()
    if version != ZIG_VERSION:
        parser.error("this is Zig %s; %s is needed, so that everybody gets the same files" % (version, ZIG_VERSION))
    jni = pathlib.Path(args.java_home or "") / "include"
    if not args.java_home or not (jni / "jni.h").is_file():
        parser.error("no jni.h: use --java-home or set JAVA_HOME to a JDK")

    check_sources()
    exports = (NATIVE / "exports.txt").read_text().split()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    platforms = args.platforms or list(PLATFORMS)
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, min(4, (os.cpu_count() or 2) // 2))) as pool:
        results = list(pool.map(lambda p: build(p, args.zig, jni, out, exports), platforms))
    shutil.rmtree(out / ".work", ignore_errors=True)

    failed = False
    hashes = []
    for platform, path, message in results:
        bad, seen = ([message], None) if path is None else problems(platform, path, exports)
        if path is not None:
            hashes.append("%s  %s/%s\n" % (sha256(path), platform, path.name))
            if message:
                print(message)
        failed |= bool(bad)
        print("%-4s %-19s %s" % ("FAIL" if bad else "ok", platform, "; ".join(bad) or "%4d KB, %d exports, needs %s%s" % (
            path.stat().st_size // 1024, len(seen["exports"]), ", ".join(sorted(seen["needs"])),
            "".join(" (%s)" % v for v in sorted(seen["versions"])))))
    if failed:
        return 1
    if len(platforms) == len(PLATFORMS):
        (out / "natives.sha256").write_text("".join(hashes))
    return 0


if __name__ == "__main__":
    sys.exit(main())
