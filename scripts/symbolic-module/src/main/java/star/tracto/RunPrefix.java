package star.tracto;

import static star.tracto.PrefixConstants.BLOCK_FLAG;
import static star.tracto.PrefixConstants.CLASSPATH_PROPERTY;
import static star.tracto.PrefixConstants.DEFAULT_PREFIX_MODEL;
import static star.tracto.PrefixConstants.DEFAULT_PREFIX_PROJECT;
import static star.tracto.PrefixConstants.EMPTY_STRING;
import static star.tracto.PrefixConstants.ERROR;
import static star.tracto.PrefixConstants.IDE_DONE_FILE;
import static star.tracto.PrefixConstants.IDE_DONE_MARKER;
import static star.tracto.PrefixConstants.IDE_LAUNCH_FILE;
import static star.tracto.PrefixConstants.IDE_MANIFEST_FLAG;
import static star.tracto.PrefixConstants.LOCAL_OUTPUT_DIRECTORY;
import static star.tracto.PrefixConstants.MAIN_METHOD;
import static star.tracto.PrefixConstants.MODEL_FLAG;
import static star.tracto.PrefixConstants.PREFIX_BLOCK_REPLAY_PATH;
import static star.tracto.PrefixConstants.PREFIX_IDE_SESSION_PREFIX;
import static star.tracto.PrefixConstants.PREFIX_MODEL_PROPERTY;
import static star.tracto.PrefixConstants.PREFIX_PREPARATION_FAILED;
import static star.tracto.PrefixConstants.PREFIX_PREPARATION_TIMEOUT;
import static star.tracto.PrefixConstants.PREFIX_PROCESS_LOG_FILE;
import static star.tracto.PrefixConstants.PREFIX_REPLAY_PATH;
import static star.tracto.PrefixConstants.PREFIX_REPLAY_PROPERTY;
import static star.tracto.PrefixConstants.PREFIX_ROOT_NOT_FOUND;
import static star.tracto.PrefixConstants.PREFIX_RUNNER_PATH;
import static star.tracto.PrefixConstants.PROJECT_FLAG;
import static star.tracto.PrefixConstants.REPLAY_FLAG;
import static star.tracto.PrefixConstants.TRACTO_ROOT_MARKER;
import static star.tracto.PrefixConstants.WINDOWS_PYTHON_PATH;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;


/** Play/Debug IntelliJ: PrefixClient originale gira nella stessa JVM del debugger. */
public final class RunPrefix {


    /** Prepara la sessione IntelliJ e avvia PrefixClient nella JVM del debugger. */
    public static void main(String[] args) throws Exception {
        Path root = findProjectRoot();
        Path session = Files.createTempDirectory(Files.createDirectories(root.resolve(LOCAL_OUTPUT_DIRECTORY)), PREFIX_IDE_SESSION_PREFIX);
        Path logPath = session.resolve(PREFIX_PROCESS_LOG_FILE);
        PrintStream console = System.out;
        PrintStream errors = System.err;
        try (OutputStream log = Files.newOutputStream(logPath)) {
            System.setOut(mirrorOutput(console, log));
            System.setErr(mirrorOutput(errors, log));
            try {
                System.out.printf("[PREFIX] Log del processo in %s%n", logPath);
                runSession(root, session, args);
            } catch (Exception error) {
                error.printStackTrace(System.err);
                throw error;
            } finally {
                System.out.flush();
                System.err.flush();
                System.setOut(console);
                System.setErr(errors);
            }
        }
    }

    /** Avvia il preparatore e poi il client nella stessa JVM. */
    private static void runSession(Path root, Path session, String[] args) throws Exception {
        Path manifest = session.resolve(IDE_LAUNCH_FILE);
        System.out.println("[TRACTO 1/5 - Preparazione] Preparo i test da completare e gli strumenti Java");
        Process helper = startPreparation(root, manifest, args);
        Thread helperOutput = forwardPreparationOutput(helper, System.out);
        Thread cleanup = new Thread(helper::destroy);
        Runtime.getRuntime().addShutdownHook(cleanup);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        String previousClasspath = System.getProperty(CLASSPATH_PROPERTY);
        try {
            waitForManifest(manifest, helper);
            System.out.println("[TRACTO 1/5 - Preparazione] I test sono pronti. Avvio la generazione");
            runInference(Files.readAllLines(manifest));
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            if (previousClasspath == null) System.clearProperty(CLASSPATH_PROPERTY);
            else System.setProperty(CLASSPATH_PROPERTY, previousClasspath);
            Files.writeString(manifest.resolveSibling(IDE_DONE_FILE), IDE_DONE_MARKER);
            if (!helper.waitFor(10, TimeUnit.SECONDS)) {
                helper.destroyForcibly();
                helper.waitFor();
            }
            helperOutput.join();
            Runtime.getRuntime().removeShutdownHook(cleanup);
        }
    }

    /** Cerca la radice di Tracto risalendo dalla cartella di lavoro. */
    private static Path findProjectRoot() {
        Path root = Path.of(EMPTY_STRING).toAbsolutePath();
        while (root != null && !Files.exists(root.resolve(TRACTO_ROOT_MARKER))) root = root.getParent();
        if (root == null) throw new IllegalStateException(PREFIX_ROOT_NOT_FOUND);
        return root;
    }

    /** Avvia il processo Python che prepara la sessione locale. */
    private static Process startPreparation(Path root, Path manifest, String[] args) throws java.io.IOException {
        List<String> arguments = Arrays.asList(args);
        boolean block = arguments.contains(BLOCK_FLAG);
        String project = arguments.stream().filter(argument -> !BLOCK_FLAG.equals(argument))
                .findFirst().orElse(DEFAULT_PREFIX_PROJECT);
        List<String> command = new ArrayList<>(List.of(root.resolve(WINDOWS_PYTHON_PATH).toString(),
                root.resolve(PREFIX_RUNNER_PATH).toString(), IDE_MANIFEST_FLAG, manifest.toString(),
                PROJECT_FLAG, project, MODEL_FLAG, System.getProperty(PREFIX_MODEL_PROPERTY, DEFAULT_PREFIX_MODEL)));
        if (block) {
            command.add(BLOCK_FLAG);
        }
        if (Boolean.getBoolean(PREFIX_REPLAY_PROPERTY)) {
            String replayPath = block ? PREFIX_BLOCK_REPLAY_PATH : PREFIX_REPLAY_PATH;
            command.add(REPLAY_FLAG);
            command.add(root.resolve(replayPath).toString());
        }
        return new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
    }

    /** Inoltra i log di Python alla console e al file durante la preparazione. */
    private static Thread forwardPreparationOutput(Process helper, PrintStream output) {
        return Thread.startVirtualThread(() -> {
            try (var input = helper.getInputStream()) {
                input.transferTo(output);
            } catch (IOException error) {
                error.printStackTrace(output);
            }
        });
    }

    /** Duplica ogni scrittura sul terminale originale e sul file condiviso. */
    private static PrintStream mirrorOutput(PrintStream console, OutputStream log) {
        return new PrintStream(new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                synchronized (log) {
                    console.write(value);
                    log.write(value);
                }
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                synchronized (log) {
                    console.write(bytes, offset, length);
                    log.write(bytes, offset, length);
                }
            }

            @Override
            public void flush() throws IOException {
                synchronized (log) {
                    console.flush();
                    log.flush();
                }
            }
        }, true, StandardCharsets.UTF_8);
    }

    /** Attende il file di avvio e segnala un arresto anticipato o un timeout. */
    private static void waitForManifest(Path manifest, Process helper) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(6);
        while (!Files.exists(manifest)) {
            if (!helper.isAlive()) throw new IllegalStateException(PREFIX_PREPARATION_FAILED);
            if (System.nanoTime() > deadline) throw new IllegalStateException(PREFIX_PREPARATION_TIMEOUT);
            Thread.sleep(200);
        }
    }

    /** Carica il runtime preparato e invoca il suo entry point nella JVM corrente. */
    private static void runInference(List<String> launch) throws Exception {
        System.setProperty(CLASSPATH_PROPERTY, launch.get(1));
        try (URLClassLoader runtime = new URLClassLoader(new java.net.URL[]{Path.of(launch.get(0)).toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            Thread.currentThread().setContextClassLoader(runtime);
            Class.forName(InferenceClient.class.getName(), true, runtime).getMethod(MAIN_METHOD, String[].class)
                    .invoke(null, (Object) launch.subList(2, launch.size()).toArray(String[]::new));
        }
    }
}

