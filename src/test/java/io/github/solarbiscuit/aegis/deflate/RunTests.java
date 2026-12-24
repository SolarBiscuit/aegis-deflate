package io.github.solarbiscuit.aegis.deflate;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs everything that has to work on one system, with the finished jar: the C test program, then all tests in every JVM mode. Needs only Java, so it runs on
 * every runner and in every container. {@code gradlew testKit} makes the folder.
 *
 * <pre>java -cp kit/tests io.github.solarbiscuit.aegis.deflate.RunTests kit linux_x86_64 [java version ...]</pre>
 *
 * With versions, their homes come from {@code JAVA_HOME_<version>_<anything>}. Without, the Java that runs this is tested.
 */
public final class RunTests {
    private static final String PACKAGE = RunTests.class.getPackageName() + '.';
    private static final int MINUTES = 12;
    /** Fewer successful tests than this means that they were not found. */
    private static final int AT_LEAST = 35;

    private record Mode(String name, String backend, List<String> options) {
    }

    private record Result(boolean good, String text) {
    }

    private final Path kit;
    private final String platform;

    private RunTests(Path kit, String platform) {
        this.kit = kit.toAbsolutePath();
        this.platform = platform;
    }

    public static void main(String[] args) throws Exception {
        RunTests run = new RunTests(Path.of(args[0]), args[1]);
        List<String> versions = List.of(args).subList(2, args.length);
        List<Future<Result>> results = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
        results.add(pool.submit(run::cProgram));
        for (String version : versions.isEmpty() ? List.of("this") : versions) {
            Path java = version.equals("this") ? Path.of(System.getProperty("java.home")) : home(version);
            int feature = version.equals("this") ? Runtime.version().feature() : Integer.parseInt(version);
            results.add(pool.submit(() -> run.output(java, feature)));
            for (Mode mode : modes(feature)) {
                results.add(pool.submit(() -> run.tests(java, feature, mode)));
            }
        }
        pool.shutdown();
        int bad = 0;
        for (Future<Result> result : results) {
            Result done;
            try {
                done = result.get();
            } catch (ExecutionException e) { // for example a program that this system cannot start
                done = new Result(false, e.getCause().toString());
            }
            System.out.println((done.good ? "ok   " : "FAIL ") + done.text);
            bad += done.good ? 0 : 1;
        }
        System.out.println(bad == 0 ? "PASS " + run.platform + ": all " + results.size() : "FAIL " + run.platform + ": " + bad + " of " + results.size());
        System.exit(bad == 0 ? 0 : 1);
    }

    private static Path home(String version) {
        for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
            if (entry.getKey().startsWith("JAVA_HOME_" + version + "_")) {
                return Path.of(entry.getValue());
            }
        }
        throw new IllegalArgumentException("no JAVA_HOME_" + version + "_*");
    }

    private static List<Mode> modes(int feature) {
        List<Mode> modes = new ArrayList<>(List.of(new Mode("", "jni", List.of())));
        if (feature >= 22) {
            modes.add(new Mode(" ffm", "ffm", List.of("-Daegis.deflate.backend=ffm")));
        }
        if (feature >= 24) {
            modes.add(new Mode(" no Unsafe", "jni", List.of("--sun-misc-unsafe-memory-access=deny", "--enable-native-access=ALL-UNNAMED")));
            modes.add(new Mode(" no native", "java", List.of("--illegal-native-access=deny")));
        }
        return modes;
    }

    private Result cProgram() throws IOException, InterruptedException {
        Path program = this.kit.resolve("native").resolve("roundtrip-" + this.platform + (this.platform.startsWith("windows") ? ".exe" : ""));
        if (!program.toFile().canExecute() && !program.toFile().setExecutable(true)) { // GitHub's artifacts lose that right
            return new Result(false, "C: cannot make " + program + " executable");
        }
        Path library;
        try (Stream<Path> files = Files.list(this.kit.resolve("native").resolve(this.platform))) {
            library = files.findFirst().orElseThrow();
        }
        Done done = start(List.of(program.toString(), library.toString()));
        return new Result(done.code == 0 && done.text.contains("PASS"), "C: " + done.text.strip());
    }

    /** Loads the right file, and says when this system compresses to other bytes than the one that built the jar. */
    private Result output(Path java, int feature) throws IOException, InterruptedException {
        List<String> command = java(java);
        Done report = start(with(command, PACKAGE + "LoaderProbe"));
        String name = "Java " + feature + " loads: ";
        if (!Pattern.compile("^aegis-deflate: jni on " + this.platform + "(?![a-z0-9_])", Pattern.MULTILINE).matcher(report.text).find()) {
            return new Result(false, name + "not jni on " + this.platform + ": " + report.text.strip());
        }
        Done done = start(with(command, PACKAGE + "OutputHash"));
        Matcher hash = Pattern.compile("^output ([0-9a-f]{64})", Pattern.MULTILINE).matcher(done.text);
        if (done.code != 0 || !hash.find()) {
            return new Result(false, "Java " + feature + " output: " + done.text.strip());
        }
        Path expected = this.kit.resolve("output.txt");
        boolean same = Files.exists(expected) && Files.readString(expected).contains(hash.group(1));
        if (!same) { // not an error: nobody promises it. GitHub shows the line on the run's page
            System.out.println("::warning::" + this.platform + " compresses to other bytes than the system that built the jar: " + hash.group(1));
        }
        return new Result(true, name + "jni on " + this.platform + ", " + (same ? "same output" : "OTHER output") + " (" + hash.group(1).substring(0, 12) + ")");
    }

    private Result tests(Path java, int feature, Mode mode) throws IOException, InterruptedException {
        List<String> command = java(java);
        command.addAll(1, mode.options);
        command.addAll(1, List.of("-Xmx2g", "-ea", "-Daegis.test.backend=" + mode.backend));
        command.addAll(List.of("org.junit.platform.console.ConsoleLauncher", "execute", "--scan-classpath", this.kit.resolve("tests").toString(), "--details", "summary",
                "--disable-ansi-colors", "--disable-banner"));
        long start = System.nanoTime();
        Done done = start(command);
        int successful = count(done.text, "successful");
        String name = "Java " + feature + mode.name + ": " + successful + " passed, " + count(done.text, "failed") + " failed, " + count(done.text, "aborted") + " skipped, "
                + TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) + " s";
        boolean good = done.code == 0 && successful >= AT_LEAST;
        List<String> notes = done.text.lines().filter(line -> line.startsWith("note: ")).toList();
        if (!notes.isEmpty()) {
            name += "; " + notes.size() + " notes, first and last: " + notes.get(0).substring(6) + ", " + notes.get(notes.size() - 1).substring(6);
        }
        return new Result(good, good ? name : name + System.lineSeparator() + done.text);
    }

    private static int count(String text, String kind) {
        Matcher matcher = Pattern.compile("\\[\\s*(\\d+) tests " + kind).matcher(text);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    private List<String> java(Path home) {
        String separator = System.getProperty("path.separator");
        return new ArrayList<>(List.of(home.resolve("bin").resolve("java").toString(), "-cp",
                this.kit.resolve("aegis-deflate.jar") + separator + this.kit.resolve("tests") + separator + this.kit.resolve("junit.jar")));
    }

    private static List<String> with(List<String> command, String more) {
        List<String> all = new ArrayList<>(command);
        all.add(more);
        return all;
    }

    private record Done(int code, String text) {
    }

    private static Done start(List<String> command) throws IOException, InterruptedException {
        Path out = Files.createTempFile("aegis-deflate-test", ".txt");
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
            boolean ended = process.waitFor(MINUTES, TimeUnit.MINUTES);
            if (!ended) {
                process.destroyForcibly().waitFor();
            }
            String text = new String(Files.readAllBytes(out), Charset.defaultCharset());
            return ended ? new Done(process.exitValue(), text) : new Done(-1, text + System.lineSeparator() + "stopped after " + MINUTES + " minutes");
        } finally {
            Files.deleteIfExists(out);
        }
    }
}
