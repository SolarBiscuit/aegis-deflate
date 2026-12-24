package io.github.solarbiscuit.aegis.deflate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Section 7 of the architecture document: every way in which loading can go wrong ends in a backend that works. */
class LoaderTest {
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final boolean FFM = Runtime.version().feature() >= 22;
    private static final String NATIVE = "aegis-deflate: jni on ";

    @TempDir
    Path temp;
    private Path home;
    private Path scratch;

    @BeforeEach
    void folders() throws IOException {
        this.home = Files.createDirectory(this.temp.resolve("home"));
        this.scratch = Files.createDirectory(this.temp.resolve("tmp"));
    }

    /** What Windows still holds a moment after a program has ended, for example because the virus scanner looks at a new library. */
    @AfterEach
    void windowsLetsGo() throws IOException, InterruptedException {
        for (Path file : WINDOWS ? files(this.temp) : List.<Path>of()) {
            patiently(() -> Files.deleteIfExists(file));
        }
    }

    private interface Action {
        void run() throws IOException;
    }

    private static void patiently(Action action) throws IOException, InterruptedException {
        long start = System.nanoTime();
        while (true) {
            long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            try {
                action.run();
                if (waited > 0) {
                    System.out.println("note: Windows let go of a file after " + waited + " ms");
                }
                return;
            } catch (FileSystemException e) {
                if (!WINDOWS || waited > 20_000) {
                    throw e;
                }
                Thread.sleep(50);
            }
        }
    }

    private Process start(List<String> options, String... arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx128m", "-Xshare:auto", "-XX:-UsePerfData",
                "-cp", System.getProperty("java.class.path"), "-Duser.home=" + this.home, "-Djava.io.tmpdir=" + this.scratch));
        command.addAll(options);
        command.add(LoaderProbe.class.getName());
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(this.temp.toFile());
        builder.environment().remove("XDG_CACHE_HOME");
        builder.environment().put("LOCALAPPDATA", this.home.toString());
        builder.redirectError(Files.createTempFile(this.temp, "err", ".txt").toFile());
        return builder.start();
    }

    private static List<String> finish(Process process) throws IOException, InterruptedException {
        List<String> lines = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines()
                .filter(line -> line.startsWith("aegis-deflate: ")).toList(); // Java sometimes prints warnings of its own here
        assertTrue(process.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), "a JVM ended badly; its output is next to the test's folder: " + lines);
        return lines;
    }

    private String run(String... options) throws IOException, InterruptedException {
        return finish(start(List.of(options))).get(0);
    }

    private static List<Path> files(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return List.of();
        }
        try (Stream<Path> all = Files.walk(folder)) {
            return all.filter(Files::isRegularFile).toList();
        }
    }

    private static Set<Path> folders(Path folder) throws IOException {
        try (Stream<Path> all = Files.list(folder)) {
            return all.filter(Files::isDirectory).collect(Collectors.toSet());
        }
    }

    private static void assertNative(String report) {
        assertTrue(report.startsWith(NATIVE), report);
    }

    @Test
    void usesOneFileInTheUsersCacheFolder() throws Exception {
        assertNative(run());
        List<Path> files = files(this.home);
        assertEquals(1, files.size(), files.toString());
        if (!WINDOWS) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(files.get(0).getParent())));
        }
        var written = Files.getLastModifiedTime(files.get(0));
        assertNative(run());
        assertEquals(files, files(this.home));
        assertEquals(written, Files.getLastModifiedTime(files.get(0)), "written again");
        assertEquals(List.of(), files(this.scratch));
    }

    @Test
    void replacesADamagedFile() throws Exception {
        assertNative(run());
        Path file = files(this.home).get(0);
        byte[] good = Files.readAllBytes(file);
        for (byte[] bad : new byte[][] {new byte[0], "not a library".getBytes(StandardCharsets.US_ASCII), changed(good)}) {
            patiently(() -> Files.write(file, bad));
            assertNative(run());
            assertArrayEquals(good, Files.readAllBytes(file));
        }
    }

    private static byte[] changed(byte[] bytes) {
        byte[] copy = bytes.clone();
        copy[copy.length / 2] ^= 1; // same length, one bit
        return copy;
    }

    @Test
    void refusesAFolderThatOthersCanChange() throws Exception {
        assumeFalse(WINDOWS);
        Path open = Files.createDirectory(this.temp.resolve("open"));
        Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rwxrwxrwx"));
        assertNative(run("-Daegis.deflate.dir=" + open));
        assertEquals(List.of(), files(open));
        assertEquals(1, files(this.home).size(), "the next folder was used");
    }

    @Test
    void refusesAFolderOfSomeoneElse() throws Exception {
        assumeFalse(WINDOWS);
        Path theirs = Path.of("/tmp"); // belongs to root and can be written to by all
        assumeTrue(Files.isWritable(theirs) && !Files.getOwner(theirs).equals(Files.getOwner(this.home)));
        assertThrows(IOException.class, () -> NativeLoader.createPrivate(theirs));
        assertNative(run("-Daegis.deflate.dir=" + theirs));
        assertEquals(1, files(this.home).size(), "the next folder was used");
    }

    @Test
    void worksWithoutAHomeFolder() throws Exception {
        for (String nowhere : new String[] {"?", "", this.temp.resolve("home").resolve("file").toString()}) {
            Files.deleteIfExists(this.home.resolve("file"));
            Files.createFile(this.home.resolve("file")); // a file where the home folder should be
            assertNative(finish(startWithoutLocalAppData("-Duser.home=" + nowhere)).get(0));
            if (!WINDOWS) {
                assertEquals(List.of(), files(this.scratch), "the temporary copy is gone");
            }
            assertEquals(Set.of(this.home, this.scratch), folders(this.temp), "a relative folder was used");
        }
    }

    private Process startWithoutLocalAppData(String option) throws IOException {
        Path before = this.home;
        try {
            this.home = Path.of("relative"); // LOCALAPPDATA has to be absolute to count
            return start(List.of(option));
        } finally {
            this.home = before;
        }
    }

    @Test
    void eachClassLoaderGetsItsOwnCopyForJni() throws Exception {
        for (int start = 0; start < 2; start++) { // the second start reuses the files of the first
            List<String> reports = finish(start(List.of("-Daegis.deflate.backend=jni"), "3"));
            assertEquals(3, reports.size());
            reports.forEach(report -> assertTrue(report.startsWith("aegis-deflate: jni on "), report));
            assertEquals(3, files(this.home).size());
        }
    }

    @Test
    void classLoadersShareAFileThatTheUserNamed() throws Exception {
        run();
        Path given = Files.move(files(this.home).get(0), this.temp.resolve("mine.lib"));
        assertNative(run("-Daegis.deflate.library=" + given));
        assertEquals(List.of(), files(this.home), "used where it is");
        List<String> reports = finish(start(List.of("-Daegis.deflate.backend=jni", "-Daegis.deflate.library=" + given), "2"));
        reports.forEach(report -> assertTrue(report.startsWith("aegis-deflate: jni on "), report));
        assertEquals(1, files(this.home).size(), "a copy for the second class loader");
    }

    @Test
    void aFileThatIsNoLibraryEndsAtJavaWithTheReason() throws Exception {
        Path bad = Files.writeString(this.temp.resolve("bad.lib"), "not a library");
        for (Path path : List.of(bad, this.temp.resolve("missing.lib"))) {
            String report = run("-Daegis.deflate.library=" + path);
            assertTrue(report.startsWith("aegis-deflate: java on "), report);
            assertTrue(report.contains("jni not used: UnsatisfiedLinkError: "), report);
            assertTrue(report.contains(FFM ? "ffm not used: IllegalArgumentException: " : "ffm not used: needs Java 22"), report);
        }
    }

    @Test
    void settingsAreFollowedAndMistakesReported() throws Exception {
        assertTrue(run("-Daegis.deflate.backend=java").startsWith("aegis-deflate: java on "));
        assertEquals(List.of(), files(this.home), "nothing was extracted");
        assertTrue(run("-Daegis.deflate.backend=jni").startsWith("aegis-deflate: jni on "));
        String report = run("-Daegis.deflate.backend=fast");
        assertNative(report);
        assertTrue(report.contains("unknown value \"fast\", ignored"), report);
        report = run("-Dos.arch=sparc");
        assertTrue(report.startsWith("aegis-deflate: java on unsupported: ") && report.contains("no library for this system"), report);
    }

    @Test
    void withoutNativeAccessItEndsAtJavaAndNamesTheOption() throws Exception {
        assumeTrue(Runtime.version().feature() >= 24);
        String report = run("--illegal-native-access=deny");
        assertTrue(report.startsWith("aegis-deflate: java on "), report);
        assertTrue(report.contains("jni not used: this JVM does not allow native code here; allow it with --enable-native-access=ALL-UNNAMED; ffm not used: this"), report);
        assertNative(run("--illegal-native-access=deny", "--enable-native-access=ALL-UNNAMED"));
    }

    /** Whoever sees the file sees all of it. With a large file the moment is long enough to be noticed. */
    @Test
    void theFileAppearsComplete() throws Exception {
        byte[] bytes = TestData.random(16 << 20);
        for (int round = 0; round < 10; round++) {
            Path target = this.home.resolve("large.lib");
            Files.deleteIfExists(target);
            Thread writer = new Thread(() -> {
                try {
                    NativeLoader.place(this.home, "large.lib", bytes);
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
            writer.start();
            while (!Files.exists(target)) {
                assertTrue(writer.isAlive() || Files.exists(target), "nothing was written");
                Thread.onSpinWait();
            }
            assertEquals(bytes.length, Files.size(target));
            writer.join();
            assertEquals(List.of(target), files(this.home), "a temporary file is left");
        }
    }

    /** Fifty times two programs that start together, always with an empty cache folder. */
    @Test
    void twoProgramsAtOnce() {
        assertEquals(List.of(), IntStream.range(0, 50).parallel().mapToObj(i -> {
            try {
                Path folder = this.temp.resolve("race" + i);
                List<String> option = List.of("-Daegis.deflate.dir=" + folder);
                Process one = start(option);
                Process two = start(option);
                List<String> reports = List.of(finish(one).get(0), finish(two).get(0));
                assertEquals(1, files(folder).size(), files(folder).toString());
                return reports;
            } catch (IOException | InterruptedException e) {
                throw new AssertionError(e);
            }
        }).flatMap(List::stream).filter(report -> !report.startsWith(NATIVE)).toList());
    }
}
