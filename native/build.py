#!/usr/bin/env python3
"""Builds the native library for every platform, on any one computer.

    python3 native/build.py [--zig PATH] [--java-home DIR] [--out DIR] [--check] [--roundtrip DIR] [platform ...]

Needs Zig 0.17.1 (https://ziglang.org/download) and any JDK, for jni.h. Writes build/natives/<platform>/<library> and build/natives/natives.sha256.
Compiles libdeflate's original sources; for x86-64 a copy gets one hint for the compiler (HINT_AFTER).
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
# A hint for the compiler, given to a copy of the file while building for x86-64; it changes no result. In the loop that searches for matches nearly
# every candidate is a miss. LLVM cannot know that, puts the code for a hit in the way and jumps twice per miss, where gcc jumps once. Without the hint,
# level 9 takes about 12 % longer than with gcc, with it about 7 % (Bench/native/yardstick.sh). Not measured on ARM, so not used there.
HINT_FILE = "hc_matchfinder.h"
HINT_BEFORE = """			if ((load_u32_unaligned(matchptr + best_len - 3) ==
			     load_u32_unaligned(in_next + best_len - 3)) &&
			    (load_u32_unaligned(matchptr) ==
			     load_u32_unaligned(in_next)))
"""
HINT_AFTER = """			if (unlikely((load_u32_unaligned(matchptr + best_len - 3) ==
				      load_u32_unaligned(in_next + best_len - 3)) &&
				     (load_u32_unaligned(matchptr) ==
				      load_u32_unaligned(in_next))))
"""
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


def with_hint(work):
    """Copies libdeflate and adds the hint to the copy."""
    copy = work / "libdeflate"
    shutil.copytree(LIBDEFLATE, copy)
    file = copy / "lib" / HINT_FILE
    text = file.read_bytes().decode()
    if text.count(HINT_BEFORE) != 1:
        sys.exit("FAIL %s: the place for the hint is not there exactly once; look at HINT_BEFORE in build.py" % HINT_FILE)
    file.write_bytes(text.replace(HINT_BEFORE, HINT_AFTER).encode())
    return copy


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
    x86 = "x86_64" in platform
    libdeflate = with_hint(work) if x86 else LIBDEFLATE
    sources = [libdeflate / path.relative_to(LIBDEFLATE) if path.is_relative_to(LIBDEFLATE) else path for path in SOURCES]
    command = [zig, "cc", "-target", target, "-mcpu=baseline", "-shared", "-fPIC", "-std=gnu11", "-O2", "-DNDEBUG", "-g0", "-s",
               "-fvisibility=hidden", VISIBILITY, "-fno-sanitize=undefined", "-Wall", "-Werror",
               "-I", NATIVE / "src", "-isystem", jni, "-I", libdeflate]
    if platform.startswith("macos"):
        command.append("-mno-outline")  # as upstream: outlining slows the compressor down
    else:
        # Zig keeps frame pointers and unrolls loops, gcc's -O2 does neither. Without these two, compressing 16 KiB and more takes up to 9 % longer
        # than with gcc (measured on x86-64). Apple's ABI wants the frame pointers.
        command += ["-fomit-frame-pointer", "-fno-unroll-loops"]
    if x86:
        # Better order and choice of instructions for CPUs of the last ten years, without using newer ones; what comes out still runs on every x86-64 CPU.
        # Without these two, level 6 takes up to 5 % longer and level 9 up to 35 % (Bench/native/yardstick.sh). Not measured on ARM, so not used there.
        # Do not write -mtune=haswell: Zig takes that for -mcpu, and the library would crash on older CPUs. too_new() watches over it.
        command += ["-Xclang", "-tune-cpu", "-Xclang", "haswell", "-mllvm", "-disable-lsr"]
    else:
        # Lets the linker drop unused functions, 1 KB in all. On x86-64 it costs 1 to 2 % of speed, up to 5 % at 256 bytes; not measured on ARM.
        command += ["-ffunction-sections", "-fdata-sections"]
    if platform.startswith("windows"):
        command.remove("-fPIC")  # always the case there
    newer = too_new(command, platform)
    if newer:
        return platform, None, "would need a newer CPU: " + ", ".join(newer)
    command += link_flags(platform, exports, work) + sources + ["-o", folder / name]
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


def roundtrip(zig, folder, platforms):
    """The C test program for every platform, and one for x86-64 that needs a newer CPU: it has to fail where old CPUs are tested, or that test proves nothing."""
    folder.mkdir(parents=True, exist_ok=True)
    jobs = [(PLATFORMS[p][0], "baseline", "roundtrip-" + p + (".exe" if p.startswith("windows") else ""), p) for p in platforms]
    jobs.append((PLATFORMS["linux_x86_64"][0], "haswell", "needs-new-cpu", "linux_x86_64"))
    for target, cpu, name, platform in jobs:
        command = [zig, "cc", "-target", target, "-mcpu=" + cpu, "-O2", "-g0", "-o", folder / name, NATIVE / "test" / "roundtrip.c"]
        command += {"linux": ["-ldl"], "musl": ["-dynamic"]}.get("musl" if platform.endswith("musl") else platform.split("_")[0], [])
        subprocess.run([str(part) for part in command], check=True)
    for extra in folder.glob("*.pdb"):
        extra.unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("platforms", nargs="*", metavar="platform", help="default: all of " + ", ".join(PLATFORMS))
    parser.add_argument("--zig", default=os.environ.get("ZIG") or shutil.which("zig"))
    parser.add_argument("--java-home", default=os.environ.get("JAVA_HOME"))
    parser.add_argument("--out", type=pathlib.Path, default=NATIVE.parent / "build" / "natives")
    parser.add_argument("--check", action="store_true", help="fail unless the files have the hashes in native/natives.sha256")
    parser.add_argument("--roundtrip", type=pathlib.Path, metavar="DIR", help="also build the C test program for every platform")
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
    if args.roundtrip:
        roundtrip(args.zig, args.roundtrip.resolve(), platforms)
    if args.check:
        known = (NATIVE / "natives.sha256").read_text().splitlines(keepends=True)
        other = [line.split()[1] for line in hashes if line not in known]
        print("FAIL other than in native/natives.sha256: " + ", ".join(other) if other else "ok   the same files as in native/natives.sha256")
        return bool(other)
    return 0


if __name__ == "__main__":
    sys.exit(main())
