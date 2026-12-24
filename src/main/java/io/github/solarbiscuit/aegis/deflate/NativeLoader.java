package io.github.solarbiscuit.aegis.deflate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Chooses the backend: finds the library for this system, puts it into a folder that only this user can write to, loads it and tests it.
 * Every step that fails leads to the next possibility, and in the end to {@code java.util.zip}.
 */
final class NativeLoader {
    static final String BACKEND = "aegis.deflate.backend";
    static final String FOLDER = "aegis.deflate.dir";
    static final String LIBRARY = "aegis.deflate.library";

    private static final String RESOURCES = "/META-INF/native/aegis-deflate/";
    /** How many class loaders of one process can each have their own copy for JNI. */
    private static final int COPIES = 64;
    private static final boolean WINDOWS = os().startsWith("windows");

    /** What was chosen, and why. */
    record Choice(DeflateBackend backend, Deflate.LoadReport report) {
    }

    /** One possible library: a platform whose file is in the jar, or a file that the user named. */
    private record Library(String platform, Path given) {
        String fileName() {
            return this.platform.startsWith("windows") ? "aegis_deflate.dll"
                    : this.platform.startsWith("macos") ? "libaegis_deflate.dylib" : "libaegis_deflate.so";
        }

        byte[] bytes() throws IOException {
            if (this.given != null) {
                return Files.readAllBytes(this.given);
            }
            String name = RESOURCES + this.platform + "/" + fileName();
            try (InputStream in = NativeLoader.class.getResourceAsStream(name)) {
                if (in == null) {
                    throw new IOException("no library for " + this.platform + " in this jar");
                }
                return in.readAllBytes();
            }
        }
    }

    /** Opens a library file: {@link JniCalls#open} or {@link FfmCalls#open}. */
    private interface Binding {
        NativeCalls open(Path library) throws Throwable;
    }

    private NativeLoader() {
    }

    /** Follows the system properties. */
    static Choice choose() {
        return choose(System.getProperty(BACKEND));
    }

    /**
     * Does the choice.
     *
     * @param only {@code "ffm"}, {@code "jni"} or {@code "java"}: nothing else is tried; null for the best that works
     */
    static Choice choose(String only) {
        Map<String, String> failures = new LinkedHashMap<>();
        if (only != null && !Set.of("ffm", "jni", "java").contains(only)) {
            failures.put(BACKEND, "unknown value \"" + only + "\", ignored");
            only = null;
        }
        String platform = platform();
        List<Library> libraries = libraries(platform, failures);
        for (String kind : List.of("jni", "ffm")) { // equally fast, but JNI is ready in a third of the time
            if (only != null && !only.equals(kind)) {
                failures.put(kind, "switched off by " + BACKEND + "=" + only);
            } else if (kind.equals("ffm") && Runtime.version().feature() < 22) {
                failures.put(kind, "needs Java 22 or newer");
            } else if (libraries.isEmpty()) {
                failures.put(kind, "no library for this system");
            } else {
                Set<String> reasons = new LinkedHashSet<>();
                Choice choice = load(kind, libraries, failures, reasons);
                if (choice != null) {
                    return choice;
                }
                failures.put(kind, String.join(" | ", reasons));
            }
        }
        return new Choice(JavaBackend.INSTANCE, new Deflate.LoadReport("java", platform, failures));
    }

    private static Choice load(String kind, List<Library> libraries, Map<String, String> failures, Set<String> reasons) {
        Binding binding = kind.equals("ffm") ? FfmCalls::open : JniCalls::open;
        for (Library library : libraries) {
            try {
                NativeCalls calls = library.given() != null ? openGiven(library, binding, reasons) : openCopy(library, 0, binding, reasons);
                if (calls != null) {
                    return new Choice(new NativeBackend(calls), new Deflate.LoadReport(kind, library.platform(), failures));
                }
            } catch (Forbidden e) {
                reasons.add(e.getMessage());
                return null; // the same for every library
            } catch (IOException | RuntimeException e) {
                reasons.add(describe(e));
            }
        }
        return null;
    }

    /** The JVM was told not to run native code from here. */
    private static final class Forbidden extends Exception {
        private static final long serialVersionUID = 1L;

        Forbidden() {
            super("this JVM does not allow native code here; allow it with --enable-native-access="
                    + (NativeLoader.class.getModule().isNamed() ? NativeLoader.class.getModule().getName() : "ALL-UNNAMED"));
        }
    }

    /** Another class loader of this process has loaded this very file, and JNI does not share. */
    private static final class Taken extends Exception {
        private static final long serialVersionUID = 1L;
    }

    /** Uses the user's file where it is; only a second class loader needs a copy. */
    private static NativeCalls openGiven(Library library, Binding binding, Set<String> reasons) throws Forbidden, IOException {
        try {
            return open(library.given(), binding, reasons);
        } catch (Taken e) {
            return openCopy(library, 1, binding, reasons);
        }
    }

    private static NativeCalls openCopy(Library library, int firstCopy, Binding binding, Set<String> reasons) throws Forbidden, IOException {
        byte[] bytes = library.bytes();
        for (Path folder : folders()) {
            try {
                createPrivate(folder);
            } catch (IOException | UnsupportedOperationException e) {
                reasons.add(describe(e));
                continue;
            }
            NativeCalls calls = openIn(folder, library, bytes, firstCopy, binding, reasons);
            if (calls != null) {
                return calls;
            }
        }
        Path folder = Files.createTempDirectory("aegis-deflate-"); // only for this user, by contract
        try {
            return openIn(folder, library, bytes, firstCopy, binding, reasons);
        } finally {
            deleteIfPossible(folder);
        }
    }

    private static NativeCalls openIn(Path folder, Library library, byte[] bytes, int firstCopy, Binding binding, Set<String> reasons)
            throws Forbidden {
        for (int copy = firstCopy; copy < COPIES; copy++) {
            try {
                return open(place(folder, fileName(library.fileName(), bytes, copy), bytes), binding, reasons);
            } catch (Taken e) {
                // the next copy is another file
            } catch (IOException e) {
                reasons.add(describe(e));
                return null;
            }
        }
        reasons.add("more than " + COPIES + " class loaders in this process use this library");
        return null;
    }

    /** Loads and tests one file. Returns null, with the reason noted, if it does not work. */
    private static NativeCalls open(Path file, Binding binding, Set<String> reasons) throws Forbidden, Taken {
        try {
            NativeCalls calls = binding.open(file);
            SelfTest.run(calls);
            return calls;
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (Throwable t) {
            if (t.getClass().getName().equals("java.lang.IllegalCallerException")) {
                throw new Forbidden();
            }
            if (t instanceof UnsatisfiedLinkError && String.valueOf(t.getMessage()).contains("another classloader")) {
                throw new Taken();
            }
            reasons.add(describe(t));
            return null;
        }
    }

    /** One line that says what went wrong. */
    private static String describe(Throwable t) {
        String message = t.getMessage() == null ? "" : ": " + t.getMessage().replaceAll("\\s+", " ");
        return t.getClass().getSimpleName() + message;
    }

    // Which library

    private static String os() {
        return System.getProperty("os.name", "?").toLowerCase(Locale.ROOT);
    }

    /** Names this system the way the bundled libraries are named, for example {@code linux_x86_64}. */
    static String platform() {
        String os = os();
        String osKey = os.startsWith("windows") ? "windows" : os.startsWith("linux") ? "linux" : os.startsWith("mac") ? "macos" : null;
        String archKey = switch (System.getProperty("os.arch", "?").toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            default -> null;
        };
        return osKey == null || archKey == null
                ? "unsupported: " + System.getProperty("os.name", "?") + "/" + System.getProperty("os.arch", "?")
                : osKey + "_" + archKey;
    }

    private static List<Library> libraries(String platform, Map<String, String> failures) {
        String given = System.getProperty(LIBRARY);
        if (given != null && !given.isBlank()) {
            try {
                return List.of(new Library(platform, Path.of(given).toAbsolutePath()));
            } catch (InvalidPathException e) {
                failures.put(LIBRARY, describe(e)); // no fallback to the bundled one: whoever sets this wants to know what runs
                return List.of();
            }
        }
        if (platform.startsWith("unsupported")) {
            return List.of();
        }
        if (platform.startsWith("linux")) { // the one that fits comes first: musl would load the file for glibc too
            Library glibc = new Library(platform, null);
            Library musl = new Library(platform + "_musl", null);
            return runsOnMusl() ? List.of(musl, glibc) : List.of(glibc, musl);
        }
        return List.of(new Library(platform, null));
    }

    /** Looks for musl among the files of this process. That musl is installed says nothing: some systems with glibc have it too. */
    private static boolean runsOnMusl() {
        try (Stream<String> files = Files.lines(Path.of("/proc/self/maps"), StandardCharsets.ISO_8859_1)) {
            return files.anyMatch(file -> file.contains("/ld-musl-"));
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
    }

    // Where to put it

    /** Folders to try, best first. The last resort, a new temporary folder, is not in the list. */
    private static List<Path> folders() {
        List<Path> folders = new ArrayList<>();
        addIfUsable(folders, System.getProperty(FOLDER), "");
        String home = System.getProperty("user.home");
        if (WINDOWS) {
            addIfUsable(folders, System.getenv("LOCALAPPDATA"), "aegis-deflate");
        } else if (os().startsWith("mac")) {
            addIfUsable(folders, home, "Library/Caches/aegis-deflate");
        } else {
            addIfUsable(folders, System.getenv("XDG_CACHE_HOME"), "aegis-deflate");
            addIfUsable(folders, home, ".cache/aegis-deflate");
        }
        return folders;
    }

    /** Leaves out what is missing or not absolute: without a home folder, Java says it is {@code "?"}. */
    private static void addIfUsable(List<Path> folders, String base, String below) {
        if (base == null || base.isBlank()) {
            return;
        }
        try {
            Path path = Path.of(base);
            if (path.isAbsolute()) {
                folders.add(path.resolve(below));
            }
        } catch (InvalidPathException e) {
            // not a folder, then
        }
    }

    /**
     * Creates the folder if necessary and makes sure that nobody else can write to it. Otherwise another user of this computer could swap the
     * library between our check and the loading of it.
     */
    static void createPrivate(Path folder) throws IOException {
        if (WINDOWS) { // the folders in a Windows profile belong to its user already
            Files.createDirectories(folder);
            return;
        }
        if (!Files.isDirectory(folder)) {
            FileAttribute<?> onlyMe = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
            Files.createDirectories(folder, onlyMe);
        }
        Set<PosixFilePermission> rights = Files.getPosixFilePermissions(folder);
        if (rights.contains(PosixFilePermission.GROUP_WRITE) || rights.contains(PosixFilePermission.OTHERS_WRITE)) {
            throw new IOException(folder + " is not used: other users can write to it");
        }
        // A file of our own shows who we are; the user name of the process may be unknown in a container.
        Path mine = Files.createTempFile(folder, "owner-", ".tmp");
        try {
            if (!Files.getOwner(folder).equals(Files.getOwner(mine))) {
                throw new IOException(folder + " is not used: it belongs to " + Files.getOwner(folder));
            }
        } finally {
            Files.deleteIfExists(mine);
        }
    }

    /** The name contains the content's hash, so versions do not get in each other's way. */
    static String fileName(String name, byte[] bytes, int copy) {
        int dot = name.lastIndexOf('.');
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 8);
            return name.substring(0, dot) + "-" + hash + (copy == 0 ? "" : "-" + copy) + name.substring(dot);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has SHA-256
        }
    }

    /**
     * Makes sure that the folder holds exactly these bytes under this name. The file appears complete or not at all, also if several programs
     * start at the same moment.
     */
    static Path place(Path folder, String name, byte[] bytes) throws IOException {
        Path target = folder.resolve(name);
        if (holds(target, bytes)) {
            return target;
        }
        Path fresh = Files.createTempFile(folder, name, ".tmp");
        try {
            Files.write(fresh, bytes);
            Files.move(fresh, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Windows does not replace a file in use. If another program was faster with the same file, all is well.
            if (!holds(target, bytes)) {
                throw e;
            }
        } finally {
            Files.deleteIfExists(fresh);
        }
        if (!holds(target, bytes)) {
            throw new IOException(target + " is not what was written to it");
        }
        return target;
    }

    private static boolean holds(Path file, byte[] bytes) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == bytes.length && Arrays.equals(Files.readAllBytes(file), bytes);
    }

    /** Linux and macOS keep a loaded library after its file is gone. Windows does not let go of the file, and it stays. */
    private static void deleteIfPossible(Path folder) {
        try (var files = Files.list(folder)) {
            for (Path file : files.toList()) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(folder);
        } catch (IOException e) {
            // nothing depends on it
        }
    }
}
