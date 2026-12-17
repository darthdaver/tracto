package star.tracto;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The checks the program makes at its start (design item A4): the loaded ResolvedReferenceType and
 * FunctionalInterfaceLogic are the module's corrected copies, JavaParser is the version of the copies, and the line
 * separator of the platform is LF.
 */
class StartupChecksTest {

    private static final String VERSION = "3.28.2";

    private static List<String> problems(Class<?> resolvedReferenceType, Class<?> functionalInterfaceLogic,
                                         String version, String lineSeparator) {
        return StartupChecks.problems(resolvedReferenceType, functionalInterfaceLogic, version, lineSeparator);
    }

    @Test
    void noProblemWhenAllIsRight() {
        assertEquals(List.of(), problems(ResolvedReferenceType.class, FunctionalInterfaceLogic.class, VERSION, "\n"));
    }

    @Test
    void aResolvedReferenceTypeWithoutTheFieldOfTheCopyIsOneProblem() {
        List<String> problems = problems(Object.class, FunctionalInterfaceLogic.class, VERSION, "\n");

        assertEquals(1, problems.size(), problems.toString());
        String sentence = problems.get(0);
        assertAll(
                () -> assertTrue(sentence.contains("ResolvedReferenceType"), sentence),
                () -> assertTrue(sentence.contains(StartupChecks.RESOLVED_REFERENCE_TYPE_FIELD), sentence),
                () -> assertTrue(sentence.contains("java.lang.Object"), sentence),
                () -> assertTrue(sentence.contains("src/assembly/jar-with-dependencies.xml"), sentence));
    }

    @Test
    void aFunctionalInterfaceLogicWithoutTheFieldOfTheCopyIsOneProblem() {
        List<String> problems = problems(ResolvedReferenceType.class, String.class, VERSION, "\n");

        assertEquals(1, problems.size(), problems.toString());
        String sentence = problems.get(0);
        assertAll(
                () -> assertTrue(sentence.contains("FunctionalInterfaceLogic"), sentence),
                () -> assertTrue(sentence.contains(StartupChecks.FUNCTIONAL_INTERFACE_LOGIC_FIELD), sentence),
                () -> assertTrue(sentence.contains("java.lang.String"), sentence),
                () -> assertTrue(sentence.contains("src/assembly/jar-with-dependencies.xml"), sentence));
    }

    @Test
    void anotherVersionOfJavaParserIsOneProblem() {
        List<String> problems = problems(ResolvedReferenceType.class, FunctionalInterfaceLogic.class, "3.28.3", "\n");

        assertEquals(1, problems.size(), problems.toString());
        String sentence = problems.get(0);
        assertAll(
                () -> assertTrue(sentence.contains("3.28.3"), sentence),
                () -> assertTrue(sentence.contains(VERSION), sentence),
                () -> assertTrue(sentence.contains("copies"), sentence));
    }

    @Test
    void aLineSeparatorOtherThanLineFeedIsOneProblem() {
        List<String> problems = problems(ResolvedReferenceType.class, FunctionalInterfaceLogic.class, VERSION, "\r\n");

        assertEquals(1, problems.size(), problems.toString());
        String sentence = problems.get(0);
        assertAll(
                () -> assertTrue(sentence.contains("line separator"), sentence),
                () -> assertTrue(sentence.contains("\\r\\n"), sentence),
                () -> assertTrue(sentence.contains("macOS or Linux"), sentence),
                () -> assertFalse(sentence.contains("\r"), "the sentence itself holds no carriage return"));
    }

    @Test
    void twoProblemsAreTwoSentences() {
        List<String> problems = problems(Object.class, FunctionalInterfaceLogic.class, "3.28.3", "\n");

        assertEquals(2, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains(StartupChecks.RESOLVED_REFERENCE_TYPE_FIELD), problems.get(0));
        assertTrue(problems.get(1).contains("3.28.3"), problems.get(1));
    }

    @Test
    void theChecksPassInTheTestJvm() {
        assertDoesNotThrow(StartupChecks::requireAll);
    }

    /** For every command: the checks come before anything else of main, also before its first argument is read. */
    @Test
    void theChecksAreTheFirstStatementOfMain() throws Exception {
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21);
        CompilationUnit unit = new JavaParser(configuration)
                .parse(Path.of("src/main/java/star/tracto/SymbolicModule.java")).getResult().orElseThrow();
        MethodDeclaration main = unit.getClassByName("SymbolicModule").orElseThrow()
                .getMethodsBySignature("main", "String[]").get(0);

        assertEquals("StartupChecks.requireAll()",
                main.getBody().orElseThrow().getStatement(0).asExpressionStmt().getExpression().toString());
    }
}
