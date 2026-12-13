package star.tracto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.regex.Pattern;

/** Shared constants for Java test-prefix generation and its oracle cycle. */
public final class PrefixConstants {
    private PrefixConstants() {}

    // Model protocol and generation status
    public static final String OK = "OK";
    public static final String LIMIT = "LIMIT";
    public static final String ERROR = "ERROR";
    public static final String CYCLE_MODE = "oracleCycleMode";
    public static final String CYCLE_LINE_MODE = "line";
    public static final String CYCLE_BLOCK_MODE = "block";
    public static final String CYCLE_REJECTED = "oracleCycleRejected";
    public static final String CYCLE_DIAGNOSTIC = "oracleCycleDiagnostic";
    public static final String STOP = "STOP";
    public static final String PREFIX_BLOCK_ENDPOINT = "/api/prefix_block";
    public static final String NEXT_TOKEN_ENDPOINT = "/api/next_token";
    public static final String LOCAL_SERVER = "http://127.0.0.1:";
    public static final String TEST_FIELD = "test";
    public static final String DIAGNOSTICS_FIELD = "diagnostics";
    /** The oracles dataset configuration packaged with the module. */
    public static final String DATASET_CONFIG_RESOURCE = "/dataset/oracles-dataset_config.json";
    /**
     * The mask of the oracle, written as the oracles dataset writes it: its {@code mask-placeholder} in a block
     * comment. Read from the dataset configuration, so that the prompts of the prefix keep the format of the training.
     */
    public static final String PREFIX_MASK = "/*" + datasetMaskPlaceholder() + "*/";
    public static final String PREFIX_END = "END_PREFIX";
    public static final String FOCAL_SOURCE_FIELD = "focalSource";
    public static final String CONTINUATION_FIELD = "continuation";
    public static final String PREVIOUS_BODY_FIELD = "previousBody";
    public static final String REJECTED_CATEGORY = "REJECTED_CATEGORY";
    public static final String REJECTED = "REJECTED";
    public static final String SYMBOLIC_ERROR = "SYMBOLIC_ERROR";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String PREFIX_FIELD = "prefix";
    public static final String CHOICE_FIELD = "choice";
    public static final String STATUS_FIELD = "status";
    public static final String REASON_FIELD = "reason";
    public static final String CYCLE_MASK = "<mask>";
    public static final String CYCLE_ASSERTION = "<assertion>";
    public static final String INFERENCE = "inference";
    public static final String THROW_EXCEPTION_LABEL = "THROW EXCEPTION";

    // Configuration and launcher
    public static final int DEFAULT_MAX_ORACLES = 4;
    public static final int DEFAULT_MAX_STEPS = 128;
    public static final String DEFAULT_JAVA_VERSION = "21";
    public static final String PREFIX_TRACE_PROPERTY = "tracto.prefix.trace";
    public static final String CLASSPATH_PROPERTY = "tracto.prefix.classpath";
    public static final String BLOCK_FLAG = "--block";
    public static final String TRACTO_ROOT_MARKER = "Avvia-Tracto.cmd";
    public static final String PREFIX_IDE_SESSION_PREFIX = "prefix-ide-original-";
    public static final String WINDOWS_PYTHON_PATH = ".venv/Scripts/python.exe";
    public static final String PREFIX_RUNNER_PATH = "scripts/prefix/run_original.py";
    public static final String IDE_MANIFEST_FLAG = "--ide-manifest";
    public static final String PROJECT_FLAG = "--project";
    public static final String DEFAULT_PREFIX_PROJECT = "simple";
    public static final String MODEL_FLAG = "--model";
    public static final String PREFIX_MODEL_PROPERTY = "tracto.prefix.model";
    public static final String DEFAULT_PREFIX_MODEL = "base";
    public static final String PREFIX_REPLAY_PROPERTY = "tracto.prefix.replay";
    public static final String REPLAY_FLAG = "--replay";
    public static final String PREFIX_REPLAY_PATH = "scripts/prefix/original-replay.json";
    public static final String PREFIX_BLOCK_REPLAY_PATH = "scripts/prefix/block-replay.json";
    public static final String MAIN_METHOD = "main";
    public static final String IDE_DONE_MARKER = "done";

    // Files and directories
    public static final String CYCLE_SEGMENT_PREFIX = "segment-";
    public static final String PREFIX_REPAIR_DIRECTORY = "prefix-repair";
    public static final String PREFIX_VALIDATION_DIRECTORY = "prefix-validation";
    public static final String BLOCK_REQUEST_FILE = "block-request.json";
    public static final String BLOCK_RESPONSE_FILE = "block-response.txt";
    public static final String REPAIR_REQUEST_FILE = "repair-request.json";
    public static final String ORACLE_TOKEN_DIRECTORY = "oracle-next-token";
    public static final String TOKEN_STEP_FILE = "token-step.json";
    public static final String PREFIX_PROCESS_LOG_FILE = "processo.txt";
    public static final String LOCAL_OUTPUT_DIRECTORY = "local-output";
    public static final String IDE_LAUNCH_FILE = "launch.txt";
    public static final String IDE_DONE_FILE = "launch.done";
    public static final String LEADING_PATH_SEPARATOR_PATTERN = "^[\\\\/]";
    public static final String REPAIR_RESPONSE_FILE = "repair-response.txt";
    public static final String FINAL_BODY_DIRECTORY = "final";
    public static final String PARTIAL_BODY_DIRECTORY = "partial";
    public static final String RECEIVER_REPAIR_FILE = "receiver-repair.txt";
    public static final String JAVA_EXTENSION = ".java";
    public static final String RESULT_FILE = "result.json";
    public static final String TOKEN_STEPS_DIRECTORY = "token-steps";
    public static final String TOKEN_STEP_FILE_FORMAT = "step-%03d.json";
    public static final String STEPS_FILE = "steps.json";
    public static final String VALIDATION_SOURCE_DIRECTORY = "validation-src";
    public static final String VALIDATION_CLASSES_DIRECTORY = "validation-classes";

    // Java syntax and compilation
    public static final String EMPTY_STRING = "";
    public static final String DASH = "-";
    public static final String SPACE = " ";
    public static final String LESS_THAN = "<";
    public static final String OPEN_BLOCK_SPACE = "{ ";
    public static final String TOKEN_DECIMAL_LITERAL = "DECIMAL_LITERAL";
    public static final String TOKEN_HEX_LITERAL = "HEX_LITERAL";
    public static final String TOKEN_OCT_LITERAL = "OCT_LITERAL";
    public static final String TOKEN_BINARY_LITERAL = "BINARY_LITERAL";
    public static final String TOKEN_FLOAT_LITERAL = "FLOAT_LITERAL";
    public static final String TOKEN_HEX_FLOAT_LITERAL = "HEX_FLOAT_LITERAL";
    public static final String TOKEN_CHAR_LITERAL = "CHAR_LITERAL";
    public static final String TOKEN_STRING_LITERAL = "STRING_LITERAL";
    public static final String TOKEN_TEXT_BLOCK = "TEXT_BLOCK";
    public static final String EMPTY_BLOCK = "{}";
    public static final String METHOD_BODY_START = " {\n";
    public static final String CLOSE_BLOCK_LINE = "\n}";
    public static final String OPEN_BLOCK_LINE = "{\n";
    public static final String ASSERT_THAT = "assertThat";
    public static final String NEWLINE = "\n";
    public static final String NEW_EXPRESSION = "new ";
    public static final String EMPTY_ARGUMENTS = "()";
    public static final String GENERATED_RECEIVER = "tractoReceiver";
    public static final String NEW_RECEIVER_ASSIGNMENT = " = new ";
    public static final String EMPTY_CALL_STATEMENT = "();";
    public static final String PACKAGE_SEPARATOR_PATTERN = "\\.";
    public static final String CLOSE_BLOCK_SPACE = " }";
    public static final String IDENTIFIER_TOKEN = "IDENTIFIER";
    public static final String RIGHT_BRACE = "}";
    public static final String JAVA_VAR = "var";
    public static final String JAVA_TRUE = "true";
    public static final String JAVA_FALSE = "false";
    public static final String JAVA_NULL = "null";
    public static final String PLUS = "+";
    public static final String BANG = "!";
    public static final String TILDE = "~";
    public static final String EQUALS_SIGN = "=";
    public static final String CANDIDATE_IDENTIFIER = "__tractoCandidate";
    public static final String PROBE_DECIMAL = "0";
    public static final String PROBE_HEX = "0x1";
    public static final String PROBE_BINARY = "0b1";
    public static final String PROBE_FLOAT = "1.0";
    public static final String PROBE_HEX_FLOAT = "0x1.0p1";
    public static final String PROBE_CHAR = "'a'";
    public static final String PROBE_STRING = "\"x\"";
    public static final String PROBE_TEXT_BLOCK = "\"\"\"\ntext\n\"\"\"";
    public static final String DECLARATION_PROBE_SUFFIX = " __tractoName; }";
    public static final String DECLARATION_NAME_PROBE = "__tractoName";
    public static final String JAVA_MODULE = "module";
    public static final String JAVA_OPEN = "open";
    public static final String JAVA_REQUIRES = "requires";
    public static final String JAVA_EXPORTS = "exports";
    public static final String JAVA_OPENS = "opens";
    public static final String JAVA_TO = "to";
    public static final String JAVA_USES = "uses";
    public static final String JAVA_PROVIDES = "provides";
    public static final String JAVA_WITH = "with";
    public static final String JAVA_TRANSITIVE = "transitive";
    public static final String JAVA_YIELD = "yield";
    public static final String JAVA_RECORD = "record";
    public static final String JAVA_SEALED = "sealed";
    public static final String JAVA_PERMITS = "permits";
    public static final String JAVA_ASSERT = "assert";
    public static final String ASSERT_CLASS = "Assert";
    public static final String DOT = ".";
    public static final String JAVAC_NO_PROCESSING = "-proc:none";
    public static final String JAVAC_NO_IMPLICIT = "-implicit:none";
    public static final String JAVAC_CLASSPATH = "-classpath";
    public static final String JAVAC_SOURCEPATH = "-sourcepath";
    public static final String JAVAC_OUTPUT = "-d";
    public static final String CURSOR = "__tractoPrefixCursor__();";
    public static final Pattern ELSE = Pattern.compile("^else\\b");
    public static final String SPACE_LESS_THAN = " <";
    public static final int MAX_CONFIGURATIONS = 100_000;

    // Validation messages
    public static final String PREFIX_ROOT_NOT_FOUND = "Aprire il progetto Tracto.";
    public static final String PREFIX_PREPARATION_FAILED = "Preparazione originale fallita: leggere i log.";
    public static final String PREFIX_PREPARATION_TIMEOUT = "Preparazione oltre sei minuti.";
    public static final String PREFIX_EMPTY_BODY = "Corpo vuoto.";
    public static final String PREFIX_CYCLE_FINISHED = "Nessun nuovo segmento: il ciclo prefix/oracolo è concluso.";
    public static final String PREFIX_FINAL_COMPILED = "Il test completo (prefix e oracoli) compila e chiama la classe sotto test.";
    public static final String PREFIX_ASSERTION_TRIMMED = "Tracto prefix: estratto il corpo prima dell'asserzione.";
    public static final String PREFIX_NO_STATEMENTS = "Nessuna istruzione prima dell'asserzione.";
    public static final String STATIC_CONTEXT_DIAGNOSTIC = "cannot be referenced from a static context";
    public static final String PREFIX_MISSING_FOCAL_CALL = "Manca una chiamata risolta alla classe sotto test.";
    public static final String PREFIX_BLOCK_REPAIRED = "Blocco compilato dopo correzione AST del ricevente.";
    public static final String PREFIX_BLOCK_COMPILED = "Blocco compilato, con chiamata risolta alla classe sotto test.";
    public static final String PREFIX_STEP_LIMIT = "Limite di passi raggiunto.";
    public static final String PREFIX_NO_CANDIDATES = "Non trovo una continuazione valida per il codice costruito finora.";
    public static final String INVALID_EMISSION_PREFIX = "Emissione non valida per ";
    public static final String BRACKET_COLON = "]: ";
    public static final String PREFIX_COMPILED = "Il codice compila e chiama la classe da verificare. Test non eseguito.";
    public static final String PREFIX_INVALID_CHOICE = "Scelta non valida.";
    public static final String PREFIX_UNKNOWN_CHOICE = "La risposta non fa parte delle scelte ammesse in questo punto.";
    public static final String PREFIX_INVALID_CONTINUATION = "Aggiungendo questa risposta, il codice non può proseguire con una sintassi Java valida.";
    public static final String PREFIX_REPEATED_CHOICE = "Ripetizione rilevata dal controllo originale di Tracto.";
    public static final String DIAGNOSTIC_SEPARATOR = "; ";
    public static final String PREFIX_SYNTAX_LIMIT = "Analisi sintattica troppo complessa; nessun token accettato.";

    private static String datasetMaskPlaceholder() {
        try (InputStream input = PrefixConstants.class.getResourceAsStream(DATASET_CONFIG_RESOURCE)) {
            if (input == null) throw new IllegalStateException("Missing resource " + DATASET_CONFIG_RESOURCE);
            JsonNode placeholder = new ObjectMapper().readTree(input).get("mask-placeholder");
            if (placeholder == null || !placeholder.isTextual() || placeholder.asText().isBlank()) {
                throw new IllegalStateException("No mask-placeholder in " + DATASET_CONFIG_RESOURCE);
            }
            return placeholder.asText();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + DATASET_CONFIG_RESOURCE, e);
        }
    }
}
