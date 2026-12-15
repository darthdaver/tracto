package star.tracto.preprocessing.utils;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.stmt.BlockStmt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.preprocessing.components.Callable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the choice of the method of the prefix class that a datapoint is made from
 * ({@link TokensUtils#testPrefixMethod}): by name, and by signature when several methods have the name (final review 2,
 * item C1); and the choice of the split test case where the position of its target is located
 * ({@link TokensUtils#targetPosition}, fix wave 2, item 8).
 */
class TestPrefixMethodTest {

    @TempDir
    Path tempDir;

    /**
     * A prefix class: a helper {@code check(String)}, then the method left whole {@code check(int, double)}, a method with
     * a parameter of the class itself (named as the prefix class, as in the file of a prefix class), and a method alone
     * with its name.
     */
    private static final String PREFIX_CLASS = """
            package com.acme;

            public class CalcTestSTARSplitTestPrefix extends BaseTest {

                boolean check(String label) {
                    return label.isEmpty();
                }

                @Override
                protected void check(int index, double value) {
                }

                void check(CalcTestSTARSplitTestPrefix other) {
                }

                public void testTwo_split_0() {
                }
            }
            """;

    private static List<MethodDeclaration> methods() {
        return new JavaParser(new ParserConfiguration()).parse(PREFIX_CLASS).getResult().orElseThrow().getType(0).getMethods();
    }

    private static Callable testPrefix(String identifier, String signature) {
        return new Callable(identifier, List.of(), List.of(), signature, List.of(), List.of(), null, "", "{ }", List.of());
    }

    @Test
    void aMethodAloneWithItsNameIsTakenWhateverItsSignature() {
        List<MethodDeclaration> methods = methods();

        Optional<MethodDeclaration> method = TokensUtils.testPrefixMethod(methods, testPrefix("testTwo_split_0", "public void testTwo_split_0(int other)"));

        assertSame(methods.get(3), method.orElseThrow());
    }

    @Test
    void ofSeveralMethodsWithTheNameTheOneWithTheSignatureIsTaken() {
        List<MethodDeclaration> methods = methods();

        assertSame(methods.get(1), TokensUtils.testPrefixMethod(methods, testPrefix("check", "protected void check(int index, double value)")).orElseThrow());
        assertSame(methods.get(0), TokensUtils.testPrefixMethod(methods, testPrefix("check", "boolean check(String label)")).orElseThrow());
    }

    /** The signature of the test prefix names the split class, as the split class writes it; the prefix class names itself. */
    @Test
    void theSignatureIsComparedAsTheSplitClassWritesIt() {
        List<MethodDeclaration> methods = methods();

        Optional<MethodDeclaration> method = TokensUtils.testPrefixMethod(methods, testPrefix("check", "void check(CalcTestSTARSplitTest other)"));

        assertSame(methods.get(2), method.orElseThrow());
    }

    @Test
    void ofSeveralMethodsWithTheNameNoneWithTheSignatureIsAnError() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> TokensUtils.testPrefixMethod(methods(), testPrefix("check", "void check(long index)")));

        assertTrue(error.getMessage().contains("3 methods of the prefix class are named check, none with the signature void check(long index)"),
                error.getMessage());
    }

    /** A split class with two split tests of one name, the second with its target inside a loop. */
    private static final String SPLIT_CLASS = """
            package com.acme;

            public class CalcTestSTARSplitTest {

                public void value_split_0() {
                    Calc first = new Calc();
                    assertEquals(2, first.two());
                }

                public void value_split_0(int factor) {
                    Calc second = new Calc();
                    for (int i = 0; i < 1; i++) {
                        int inner = second.three();
                        assertEquals(3, inner);
                    }
                }
            }
            """;

    /** The prefix of the second split test of {@link #SPLIT_CLASS}. */
    private static final String SECOND_PREFIX = """
            package com.acme;

            public class CalcTestSTARSplitTestPrefix {

                public void value_split_0(int factor) {
                    Calc second = new Calc();
                    for (int i = 0; i < 1; i++) {
                        int inner = second.three();
                    }
                }
            }
            """;

    /** The class in the file of its name (the primary type of a compilation unit is known from its file). */
    private CompilationUnit parse(String className, String source) throws IOException {
        Path file = Files.writeString(tempDir.resolve(className + ".java"), source);
        return new JavaParser(new ParserConfiguration()).parse(file).getResult().orElseThrow();
    }

    @Test
    void ofSeveralSplitTestsOfTheNameTheTargetIsLocatedInTheOneWithTheSignature() throws IOException {
        CompilationUnit splitClass = parse("CalcTestSTARSplitTest", SPLIT_CLASS);
        MethodDeclaration prefix = parse("CalcTestSTARSplitTestPrefix", SECOND_PREFIX).getType(0).getMethods().get(0);
        assertEquals(2, splitClass.getPrimaryType().orElseThrow().getMethodsByName("value_split_0").size());

        Optional<Node> position = TokensUtils.targetPosition(Optional.of(splitClass), prefix,
                testPrefix("value_split_0", "public void value_split_0(int factor)"));

        assertTrue(position.orElseThrow() instanceof BlockStmt block && block.toString().contains("int inner = second.three();"),
                position.toString());
    }

    @Test
    void ofSeveralSplitTestsOfTheNameNoneWithTheSignatureTheTargetIsNotLocated() throws IOException {
        CompilationUnit splitClass = parse("CalcTestSTARSplitTest", SPLIT_CLASS);
        MethodDeclaration prefix = parse("CalcTestSTARSplitTestPrefix", SECOND_PREFIX).getType(0).getMethods().get(0);
        // The split class is read (the test above locates the target in it): the result depends on the signature only
        assertTrue(TokensUtils.targetPosition(Optional.of(splitClass), prefix,
                testPrefix("value_split_0", "public void value_split_0(int factor)")).isPresent());

        assertEquals(Optional.empty(), TokensUtils.targetPosition(Optional.of(splitClass), prefix,
                testPrefix("value_split_0", "public void value_split_0(String factor)")));
    }

    @Test
    void noMethodWithTheName() {
        assertEquals(Optional.empty(), TokensUtils.testPrefixMethod(methods(), testPrefix("testThree_split_0", "public void testThree_split_0()")));
    }
}
