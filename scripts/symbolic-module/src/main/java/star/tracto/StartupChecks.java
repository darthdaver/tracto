package star.tracto;

import com.github.javaparser.JavaParserBuild;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.resolution.types.ResolvedReferenceType;

import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;

/**
 * The checks the program makes before anything else, for every command (design item A4 of
 * docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md): the loaded ResolvedReferenceType and
 * FunctionalInterfaceLogic are the module's corrected copies (src/main/java/com/github/javaparser), not JavaParser's
 * original classes; JavaParser is the version the copies were made from; the line separator of the platform is LF
 * (the printed texts of the datasets take it, and a dataset holds no carriage return).
 */
public final class StartupChecks {

    /** The private field of the TRACTO block of the copy of ResolvedReferenceType (absent from the original). */
    public static final String RESOLVED_REFERENCE_TYPE_FIELD = "BOUND_COMPARISONS_IN_PROGRESS";

    /** The private field of the TRACTO block of the copy of FunctionalInterfaceLogic (absent from the original). */
    public static final String FUNCTIONAL_INTERFACE_LOGIC_FIELD = "ABSTRACT_METHODS_ORDER";

    /** The version of JavaParser the copies were made from. */
    public static final String JAVAPARSER_VERSION = "3.28.2";

    private static final String BUILD_THE_JAR = "build the jar with the module's descriptor "
            + "src/assembly/jar-with-dependencies.xml (mvn clean package) and check it with "
            + "tools/gen/jar_copies_check.py.";

    private StartupChecks() {
    }

    /**
     * The problems found, one sentence each, that says what is wrong and what to do.
     *
     * @param resolvedReferenceType    the class loaded as ResolvedReferenceType
     * @param functionalInterfaceLogic the class loaded as FunctionalInterfaceLogic
     * @param javaParserVersion        the version of JavaParser on the class path
     * @param lineSeparator            the line separator of the platform
     * @return the sentences, in the order of the parameters; empty when all is right
     */
    public static List<String> problems(Class<?> resolvedReferenceType, Class<?> functionalInterfaceLogic,
                                        String javaParserVersion, String lineSeparator) {
        List<String> problems = new ArrayList<>();
        if (!declaresField(resolvedReferenceType, RESOLVED_REFERENCE_TYPE_FIELD)) {
            problems.add(notTheCopy("com.github.javaparser.resolution.types.ResolvedReferenceType",
                    resolvedReferenceType, RESOLVED_REFERENCE_TYPE_FIELD));
        }
        if (!declaresField(functionalInterfaceLogic, FUNCTIONAL_INTERFACE_LOGIC_FIELD)) {
            problems.add(notTheCopy("com.github.javaparser.resolution.logic.FunctionalInterfaceLogic",
                    functionalInterfaceLogic, FUNCTIONAL_INTERFACE_LOGIC_FIELD));
        }
        if (!JAVAPARSER_VERSION.equals(javaParserVersion)) {
            problems.add("JavaParser is " + javaParserVersion + ", not " + JAVAPARSER_VERSION + ", the version of the "
                    + "corrected copies under src/main/java/com/github/javaparser: make the copies again from the "
                    + "sources of the new version (and check their TRACTO corrections), or go back to "
                    + JAVAPARSER_VERSION + ".");
        }
        if (!"\n".equals(lineSeparator)) {
            problems.add("The line separator of this platform is " + visible(lineSeparator) + ", not \\n: the printed "
                    + "texts of the datasets take the platform's separator and must hold no carriage return; run on "
                    + "macOS or Linux.");
        }
        return problems;
    }

    /**
     * Makes the checks on the classes loaded by this program, the version of JavaParser read at run time and the line
     * separator of the platform; prints each problem on the standard error.
     *
     * @throws IllegalStateException with all the problems, when there is one
     */
    public static void requireAll() {
        List<String> problems = problems(ResolvedReferenceType.class, FunctionalInterfaceLogic.class,
                javaParserVersion(), System.lineSeparator());
        if (!problems.isEmpty()) {
            problems.forEach(System.err::println);
            throw new IllegalStateException("The program cannot run: " + String.join(" ", problems));
        }
    }

    /** The version of JavaParser, read at run time (PROJECT_VERSION is a constant: javac would copy its value). */
    private static String javaParserVersion() {
        try {
            return (String) JavaParserBuild.class.getField("PROJECT_VERSION").get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("The version of JavaParser cannot be read (JavaParserBuild.PROJECT_VERSION)", e);
        }
    }

    private static boolean declaresField(Class<?> type, String name) {
        try {
            type.getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    private static String notTheCopy(String expected, Class<?> loaded, String field) {
        String other = loaded.getName().equals(expected) ? "" : loaded.getName() + " ";
        return "The class loaded as " + expected + " (" + other + "from " + location(loaded)
                + ") does not declare the field " + field + ": it is not the module's corrected copy; " + BUILD_THE_JAR;
    }

    private static String location(Class<?> type) {
        CodeSource source = type.getProtectionDomain().getCodeSource();
        return source == null || source.getLocation() == null ? "the JDK" : source.getLocation().toString();
    }

    private static String visible(String text) {
        return text == null ? "null" : text.replace("\r", "\\r").replace("\n", "\\n");
    }
}
